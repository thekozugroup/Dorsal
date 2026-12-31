package dev.dorsal

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.Provider
import dev.dorsal.agent.RemotePlanner
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal fun blueprintPlanner(answer: (JSONObject) -> ForgeDraft) = RemotePlanner(OkHttpClient.Builder().addInterceptor {
    val body = okio.Buffer().also { buffer -> it.request().body!!.writeTo(buffer) }.readUtf8()
    val arguments = JSONObject.quote(answer(JSONObject(body)).json().toString())
    val reply = """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[{"id":"one","type":"function","function":{"name":"make_blueprint","arguments":$arguments}}]}}]}"""
    Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200)
        .message("OK").body(reply.toResponseBody()).build()
}.build())

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForgeStudioTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("blueprints", Context.MODE_PRIVATE)
    private val offline = AgentSettings()
    private val cloud = AgentSettings(Provider.OPENAI, key = "fixture-key-123")
    private val note = ForgeDraft("Welcome", ForgeType.NFC, content = "Hello")

    @Before @After fun reset() {
        prefs.edit(commit = true) { clear() }
    }

    private suspend fun ForgeStudio.awaitIdle() = withTimeout(5_000) {
        while (busy) delay(1)
    }

    private suspend fun CoroutineScope.studio(planner: RemotePlanner = RemotePlanner()) =
        ForgeStudio(app, this, planner).also { it.awaitIdle() }

    @Test fun contextLimitKeepsForgeDraftAndOffersLocalApply() = runBlocking {
        val calls = AtomicInteger()
        val studio = studio(RemotePlanner(OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(422).message("Rejected")
                .body("""{"error":{"code":"context_length_exceeded","message":"private fixture text"}}""".toResponseBody()).build()
        }.build()))
        val drafts = listOf(note, note.copy(type = ForgeType.QR),
            ForgeDraft("TV", ForgeType.REMOTE, buttons = listOf("Power")))
        for (value in drafts) {
            studio.open(value)
            var cleared = false
            studio.reviseWithProvider("rename to Home", cloud, false) { cleared = true }
            studio.awaitIdle()
            assertFalse(cleared)
            assertNull(studio.revisionPreview)
            assertEquals(value, studio.draft)
            assertTrue(studio.error.contains("Use Apply"))
            assertFalse(studio.error.contains("private fixture text"))
            assertEquals("", studio.revise("rename to Home", cloud))
            assertEquals(value.copy(title = "Home"), studio.draft)
        }
        assertEquals(3, calls.get())
    }

    @Test fun newDraftPersistsOnlyOnSaveAndRestoresAsAnEditableCopy() = runBlocking {
        val studio = studio()
        assertTrue(studio.ready)
        assertFalse(studio.dirty)
        studio.open(note.copy(title = "  Welcome  "))
        assertTrue(studio.dirty)
        assertTrue(ForgeArchive(app).read().isEmpty())
        studio.save(offline)
        studio.awaitIdle()
        val original = studio.items.single()
        assertEquals(note, original.draft)
        assertFalse(studio.dirty)
        assertTrue(studio.canPin)
        studio.close()
        assertNull(studio.draft)
        val reopened = studio()
        assertEquals(listOf(original), reopened.items)
        reopened.open(original.draft, original)
        reopened.duplicate()
        assertNull(reopened.saved)
        assertTrue(reopened.dirty)
        assertFalse(reopened.canPin)
        assertEquals(note.copy(title = "Welcome copy"), reopened.draft)
        reopened.save(offline)
        reopened.awaitIdle()
        assertEquals(2, reopened.items.size)
        assertNotEquals(original.id, reopened.saved!!.id)
        reopened.delete()
        reopened.awaitIdle()
        assertNull(reopened.draft)
        assertEquals(listOf(original), ForgeArchive(app).read())
    }

    @Test fun pinFollowsCommittedChangesAndDeletingOneDoesNotRemoveAnother() = runBlocking {
        val studio = studio()
        studio.open(note)
        studio.save(offline)
        studio.awaitIdle()
        studio.pin()
        val first = requireNotNull(studio.pinned)
        val changed = note.copy(content = "Meet at the west entrance")
        studio.edit(changed)
        assertTrue(studio.dirty)
        assertFalse(studio.canPin)
        studio.pin()
        assertEquals(first, studio.pinned)
        studio.save(offline)
        studio.awaitIdle()
        assertEquals(first.copy(draft = changed), studio.pinned)
        studio.open(ForgeDraft("TV"))
        studio.save(offline)
        studio.awaitIdle()
        val tv = studio.items.first()
        assertEquals(2, studio.items.size)
        val pinned = requireNotNull(studio.pinned)
        studio.open(pinned.draft, pinned)
        studio.delete()
        studio.awaitIdle()
        assertNull(studio.pinned)
        assertEquals(listOf(tv), ForgeArchive(app).read())
    }

    @Test fun nameConflictIsCaseInsensitiveWithinOneFileType() = runBlocking {
        val studio = studio()
        studio.open(note)
        studio.save(offline)
        studio.awaitIdle()
        studio.open(note.copy(title = "  wElCoMe ", content = "Another"))
        studio.save(offline)
        studio.awaitIdle()
        assertTrue(studio.error.isNotBlank())
        assertTrue(studio.dirty)
        assertEquals(note, ForgeArchive(app).read().single().draft)
        studio.open(ForgeDraft("Welcome", ForgeType.QR, content = "Hello"))
        studio.save(offline)
        studio.awaitIdle()
        assertEquals(2, ForgeArchive(app).read().size)
    }

    @Test fun fullCollectionRefusesAdditionsButAllowsEdits() = runBlocking {
        val entries = List(ForgeArchive.LIMIT) { Blueprint("id$it", note.copy(title = "Note $it")) }
        ForgeArchive(app).write(entries)
        val studio = studio()
        studio.open(note)
        studio.save(offline)
        studio.awaitIdle()
        assertTrue(studio.error.isNotBlank())
        assertEquals(entries, ForgeArchive(app).read())
        val last = entries.last()
        studio.open(last.draft, last)
        studio.edit(last.draft.copy(content = "Revised"))
        studio.save(offline)
        studio.awaitIdle()
        assertEquals(ForgeArchive.LIMIT, studio.items.size)
        assertEquals(last.id, studio.items.first().id)
        assertEquals("Revised", ForgeArchive(app).read().first().draft.content)
    }

    @Test fun malformedArchiveIsPreservedUntilItCanBeRead() = runBlocking {
        prefs.edit(commit = true) { putString("items", "broken") }
        val studio = studio()
        assertFalse(studio.ready)
        assertTrue(studio.error.isNotEmpty())
        studio.open(note)
        studio.save(offline)
        studio.awaitIdle()
        assertEquals("broken", prefs.getString("items", ""))
        ForgeArchive(app).write(listOf(Blueprint("first", note)))
        studio.load()
        studio.awaitIdle()
        assertTrue(studio.ready)
        assertEquals(note, studio.items.single().draft)
        prefs.edit(commit = true) { putString("items", "unreadable after reload") }
        studio.load()
        studio.awaitIdle()
        assertFalse(studio.ready)
        studio.save(offline)
        studio.awaitIdle()
        assertEquals("unreadable after reload", prefs.getString("items", ""))
    }

    @Test fun switchingFileTypesCannotSaveStaleFieldsThatBreakTheCollection() = runBlocking {
        val studio = studio()
        studio.open(note)
        studio.save(offline)
        studio.awaitIdle()
        val before = ForgeArchive(app).read()
        for (invalid in listOf(
            ForgeDraft("Remote", content = "Unused note"),
            note.copy(title = "Note", buttons = listOf("Mute")),
            ForgeDraft("Remote").copy(type = ForgeType.QR, content = "Hi")
        )) {
            studio.open(invalid)
            studio.save(offline)
            studio.awaitIdle()
            assertTrue(studio.error.isNotEmpty())
            assertEquals(before, ForgeArchive(app).read())
        }
    }

    @Test fun failedProviderUsesLocalDraftAndDemoMakesNoRequest() = runBlocking {
        val requests = AtomicInteger()
        val planner = RemotePlanner(OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw IOException("private error details")
        }.build())
        val studio = studio(planner)
        studio.prompt = "Make a QR code for https://example.org/visit"
        studio.generate(cloud, demo = false)
        studio.awaitIdle()
        assertEquals(1, requests.get())
        assertEquals("https://example.org/visit", studio.draft?.content)
        assertTrue(studio.message.contains("on this phone"))
        assertFalse(studio.message.contains("private error details"))
        assertEquals("Make a QR code for https://example.org/visit", studio.history.single().request)
        assertTrue(studio.history.single().reply.contains("on this phone"))
        assertTrue(studio.prompt.isEmpty())
        assertTrue(studio.items.isEmpty())
        val first = studio.draft
        studio.prompt = "Make an NFC note that says Hello"
        studio.generate(cloud, demo = false)
        studio.awaitIdle()
        assertEquals(first, studio.draft)
        assertTrue(studio.error.isNotBlank())
        studio.close()
        studio.prompt = "Make an NFC note that says Hello"
        studio.generate(cloud, demo = true)
        studio.awaitIdle()
        assertEquals(1, requests.get())
        assertEquals(ForgeType.NFC, studio.draft?.type)
        assertEquals("Hello", studio.draft?.content)
    }

    @Test fun oversizedProviderNoteIsRejectedWithoutSubstitutingALocalDraft() = runBlocking {
        val oversized = note.copy(content = "a".repeat(300))
        val studio = studio(blueprintPlanner { oversized })
        val request = "Make an NFC note that says ${oversized.content}"
        studio.prompt = request
        studio.generate(cloud, demo = false)
        studio.awaitIdle()
        assertNull(studio.draft)
        assertEquals(request, studio.prompt)
        assertTrue(studio.error, studio.error.contains("valid blueprint"))
        assertTrue(ForgeArchive(app).read().isEmpty())
    }

    @Test fun providerRevisionUsesOnlyTheLatestDraftAndRequestAndDoesNotSave() = runBlocking {
        lateinit var body: JSONObject
        val revised = note.copy(title = "Entry", content = "Welcome back")
        val studio = studio(blueprintPlanner { body = it; revised })
        studio.open(note)
        studio.save(cloud)
        studio.awaitIdle()
        studio.pin()
        studio.revise("rename to Home", cloud)
        val request = "Call it Entry and change the message to Welcome back"
        var cleared = false
        studio.reviseWithProvider(request, cloud, demo = false) { cleared = true }
        assertTrue(studio.generating)
        assertTrue(studio.progress.contains(cloud.provider.title))
        studio.awaitIdle()
        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        val input = JSONObject(messages.getJSONObject(1).getString("content"))
        assertEquals(2, input.length())
        assertEquals(note.copy(title = "Home"), ForgeDraft.fromJson(input.getJSONObject("blueprint")))
        assertEquals(request, input.getString("request"))
        assertFalse(body.toString().contains("rename to Home"))
        assertEquals(1, body.getJSONArray("tools").length())
        assertTrue(cleared)
        assertEquals(note.copy(title = "Home"), studio.draft)
        assertEquals(1, studio.history.size)
        studio.acceptRevision(requireNotNull(studio.revisionPreview), cloud)
        assertNull(studio.revisionPreview)
        assertEquals(revised, studio.draft)
        assertEquals("Renamed the blueprint. Updated the NFC note text.", studio.history.last().reply)
        assertEquals(note, studio.pinned?.draft)
        assertEquals(note, ForgeArchive(app).read().single().draft)
        assertNull(studio.review)
    }

    @Test fun providerRevisionRejectsUnsafeInputAndUntrustedReplies() = runBlocking {
        val pending = cloud.copy(key = "pending-key")
        var answer = note
        val calls = AtomicInteger()
        val studio = ForgeStudio(app, this, blueprintPlanner { calls.incrementAndGet(); answer }) { pending }
        studio.awaitIdle()
        studio.open(note)
        studio.reviseWithProvider("rename to Home", offline, false)
        studio.reviseWithProvider("rename to Home", cloud, true)
        for (input in listOf(pending.key, cloud.key, "x".repeat(1001))) studio.reviseWithProvider(input, cloud, false)
        for (input in listOf(pending.key, cloud.key, "")) {
            studio.open(note.copy(content = input))
            studio.reviseWithProvider("rename to Home", cloud, false)
        }
        studio.awaitIdle()
        assertEquals(0, calls.get())
        studio.open(note)
        studio.reviseWithProvider("rename to Home", cloud, false)
        studio.stopGenerating()
        studio.awaitIdle()
        assertEquals(0, calls.get())
        val bad = listOf(note.copy(type = ForgeType.QR), note.copy(content = "Invented"),
            note.copy(title = "Home", content = "Home"),
            note.copy(title = pending.key), note.copy(title = cloud.key), note)
        for (candidate in bad) {
            answer = candidate
            studio.reviseWithProvider("rename to Home", cloud, false)
            studio.awaitIdle()
            assertTrue(studio.error.isNotBlank())
            assertEquals(note, studio.draft)
            assertTrue(studio.history.isEmpty())
        }
        assertEquals(bad.size, calls.get())
    }

    @Test fun localRevisionsPreserveSavedAndPinnedCopiesAndNeverAskTheProvider() = runBlocking {
        val calls = AtomicInteger()
        val studio = studio(RemotePlanner(OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            throw IOException()
        }.build()))
        studio.open(note)
        studio.save(cloud)
        studio.awaitIdle()
        studio.pin()
        studio.prompt = "Unrelated request"
        for (bad in listOf("send", "rename to Welcome", "set text to ${"a".repeat(300)}")) {
            assertEquals(bad, studio.revise(bad, cloud))
            assertTrue(studio.error.isNotBlank())
            assertEquals(note, studio.draft)
        }
        assertEquals("", studio.revise("rename to ${cloud.key}", cloud))
        assertTrue(studio.error.contains("key"))
        assertTrue(studio.history.isEmpty())
        assertEquals("", studio.revise("rename to Home", cloud))
        assertEquals(note.copy(title = "Home"), studio.draft)
        assertEquals("", studio.revise("set text to Welcome back", cloud))
        assertEquals(note.copy(title = "Home", content = "Welcome back"), studio.draft)
        assertEquals(listOf("rename to Home", "set text to Welcome back"), studio.history.map { it.request })
        studio.reviseWithProvider(" Undo that! ", cloud, false)
        assertEquals(note.copy(title = "Home"), studio.draft)
        assertEquals("Undid the last revision on this phone.", studio.message)
        assertEquals("undo that", studio.revise("undo that", cloud))
        assertEquals(note.copy(title = "Home"), studio.draft)
        assertEquals(note, studio.saved?.draft)
        assertEquals(note, studio.pinned?.draft)
        assertEquals(note, ForgeArchive(app).read().single().draft)
        assertEquals("Unrelated request", studio.prompt)
        assertEquals(0, calls.get())
    }

    @Test fun stalePreviewsAndUndoCannotReplaceNewEdits() = runBlocking {
        val studio = studio(blueprintPlanner { note.copy(title = "Entry", content = "Entry") })
        studio.open(note)
        for (reset in listOf<() -> Unit>({ studio.edit(note) }, { studio.open(note) }, studio::resetRevisions)) {
            studio.revise("rename to Home", cloud)
            studio.reviseWithProvider("Call it Entry", cloud, false)
            studio.awaitIdle()
            val preview = requireNotNull(studio.revisionPreview)
            assertEquals(note.copy(title = "Home"), studio.draft)
            reset()
            val after = studio.draft
            assertNull(studio.revisionPreview)
            studio.acceptRevision(preview, cloud)
            assertEquals("undo that", studio.revise("undo that", cloud))
            assertEquals(after, studio.draft)
        }
    }

    @Test fun historyIsBoundedAndBelongsOnlyToTheOpenEditor() = runBlocking {
        val studio = studio()
        studio.open(ForgeDraft("Remote"))
        studio.revise("keep only Power and Mute", offline)
        studio.revise("switch to LG", offline)
        assertEquals(listOf("Power", "Mute"), studio.draft?.buttons)
        assertTrue(studio.history.last().reply.contains("LG"))
        repeat(7) { studio.revise("rename to Room $it", offline) }
        assertEquals((1..6).map { "rename to Room $it" }, studio.history.map { it.request })
        studio.save(offline)
        studio.awaitIdle()
        assertEquals(6, studio.history.size)
        assertFalse(prefs.getString("items", "")!!.contains("rename to"))
        studio.open(note)
        assertTrue(studio.history.isEmpty())
        studio.revise("rename to Home", offline)
        studio.close()
        assertTrue(studio.history.isEmpty())
    }

    @Test fun cancellationSkipsOfflineFallbackAndLeavesPromptForRetry() = runBlocking {
        val reached = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val planner = RemotePlanner(OkHttpClient.Builder().addInterceptor {
            reached.countDown()
            finish.await(5, TimeUnit.SECONDS)
            throw IOException("Cancelled request")
        }.build())
        val studio = studio(planner)
        val prompt = "Create a QR code for Hello"
        studio.prompt = prompt
        studio.generate(cloud, demo = false)
        try {
            assertTrue(withContext(Dispatchers.IO) { reached.await(5, TimeUnit.SECONDS) })
            assertTrue(studio.generating)
            studio.stopGenerating()
        } finally { finish.countDown() }
        studio.awaitIdle()
        assertFalse(studio.generating)
        assertEquals(prompt, studio.prompt)
        assertNull(studio.draft)
        assertTrue(studio.items.isEmpty())
    }

    @Test fun unsavedProviderCredentialsStayOutOfPromptsAndFiles() = runBlocking {
        val studio = ForgeStudio(app, this, RemotePlanner()) { cloud }
        studio.awaitIdle()
        studio.prompt = "NFC note ${cloud.key}"
        studio.generate(offline, demo = true)
        assertTrue(studio.error.contains("key"))
        assertNull(studio.draft)
        studio.open(note.copy(content = cloud.key))
        studio.save(offline)
        assertTrue(studio.error.contains("key"))
        assertTrue(studio.items.isEmpty())
        assertNull(studio.beginExport(offline))
        studio.send(offline, demo = true, rpc = null)
        assertTrue(studio.error.contains("key"))
    }

    @Test fun credentialsAreRejectedBeforeStorageExportOrDeviceWork() = runBlocking {
        val studio = studio()
        studio.prompt = "Make a QR code for " + cloud.key
        studio.generate(cloud, demo = true)
        studio.awaitIdle()
        assertNull(studio.draft)
        assertTrue(studio.error.isNotEmpty())
        for (bad in listOf(note.copy(title = cloud.key), note.copy(content = cloud.key))) {
            studio.open(bad)
            studio.save(cloud)
            studio.awaitIdle()
            assertTrue(studio.items.isEmpty())
            assertNull(studio.beginExport(cloud))
            studio.send(cloud, demo = true, rpc = null)
            assertTrue(studio.error.isNotEmpty())
            assertFalse(studio.error.contains(cloud.key))
            assertTrue(studio.message.isEmpty())
        }
    }

    @Test fun exportHandlesCancelAndInvalidDestinationsAndWritesExactPreview() = runBlocking {
        val studio = studio()
        studio.open(note)
        val expected = note.compile()
        assertEquals(expected.name, studio.beginExport(offline))
        assertTrue(studio.busy)
        studio.edit(note.copy(content = "Ignored during export"))
        assertEquals(note, studio.draft)
        studio.export(null)
        assertFalse(studio.busy)
        assertTrue(studio.error.isEmpty())
        studio.beginExport(offline)
        studio.export(Uri.parse("file:///invalid"))
        assertFalse(studio.busy)
        assertTrue(studio.error.isNotEmpty())
        val uri = Uri.parse("content://test.library/saved")
        val bytes = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(uri, bytes)
        studio.beginExport(offline)
        studio.export(uri)
        studio.awaitIdle()
        assertEquals("", studio.error)
        assertArrayEquals(expected.text.encodeToByteArray(), bytes.toByteArray())
        assertTrue(studio.dirty)
        assertTrue(ForgeArchive(app).read().isEmpty())
    }

    @Test fun disconnectedSendOffersRecoveryWhileDemoOnlyPreviewsThePath() = runBlocking {
        val studio = studio()
        studio.open(note)
        studio.send(offline, demo = false, rpc = null)
        assertFalse(studio.sending)
        assertTrue(studio.error.isNotBlank())
        studio.send(offline, demo = true, rpc = null)
        assertTrue(studio.message.contains(note.compile().path))
        assertTrue(studio.error.isEmpty())
        assertTrue(studio.dirty)
        assertTrue(studio.items.isEmpty())
    }

    @Test fun badUsbStorageIsEphemeralCredentialCheckedAndDemoOnly() = runBlocking {
        val studio = studio()
        studio.openBadUsb()
        assertNotNull(studio.badUsbDraft)
        assertNull(studio.draft)
        studio.sendBadUsb(offline, demo = true, rpc = null)
        assertTrue(studio.error.isNotBlank())
        studio.editBadUsb(BadUsbDraft("Test", "REM test\nSTRING ${cloud.key}\nENTER"))
        studio.sendBadUsb(cloud, demo = false, rpc = null)
        assertTrue(studio.error.contains("key"))
        assertNull(studio.review)
        studio.editBadUsb(BadUsbDraft("Test", "REM test\nGUI r\nSTRING notepad\nENTER"))
        studio.sendBadUsb(offline, demo = true, rpc = null)
        assertTrue(studio.error.isEmpty())
        assertTrue(studio.message.contains("/ext/badusb/Test.txt"))
        assertTrue(studio.message.contains("No file was written or run"))
        assertNull(studio.review)
        assertFalse(studio.sending)
        assertTrue(studio.items.isEmpty())
        studio.prompt = "Make a QR code for Hello"
        studio.generate(offline, demo = true)
        assertTrue(studio.error.contains("Close the BadUSB script"))
        assertNotNull(studio.badUsbDraft)
        assertNull(studio.draft)
        studio.close()
        assertNull(studio.badUsbDraft)
    }
}
