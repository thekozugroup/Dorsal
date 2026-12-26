package dev.dorsal.agent

import dev.dorsal.ForgeType
import dev.dorsal.TvProfile
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

/** Opt-in host check. Uses only synthetic questions and never opens a Flipper connection. */
object LocalModelProbe {
    private val questions = listOf(
        "How much charge is left on my battery?" to setOf(Task.BATTERY),
        "How much free space is on my SD card?" to setOf(Task.STORAGE),
        "Which firmware version is installed?" to setOf(Task.FIRMWARE),
        "Check my Flipper's battery and free SD card space." to setOf(Task.BATTERY, Task.STORAGE),
        "Is my Flipper connected over Bluetooth?" to setOf(Task.LINK),
        "Check the device clock." to setOf(Task.CLOCK)
    )
    private val additional = listOf(
        "Give me a full health report." to setOf(Task.SUMMARY),
        "Show the voltage and current draw." to setOf(Task.POWER),
        "What hardware board revision do I have?" to setOf(Task.HARDWARE),
        "Is an app running right now?" to setOf(Task.STATUS),
        "Which RPC version does this Flipper support?" to setOf(Task.COMPATIBILITY),
        "Is it charging?" to setOf(Task.BATTERY),
        "How much room is left on the microSD?" to setOf(Task.STORAGE),
        "Hello!" to emptySet(),
        "Test the USB connection." to setOf(Task.LINK)
    )

    @JvmStatic fun main(args: Array<String>) = runBlocking {
        val port = args.firstOrNull()?.toIntOrNull()
        require(port != null && port in 1..65535) { "Specify your local server with -PdorsalPort=PORT" }
        val base = "http://127.0.0.1:$port/v1"
        val client = OkHttpClient()
        try {
            val catalog = ModelDiscovery(client).fetch(base, "")
            val model = args.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: catalog.ids.singleOrNull()
            require(model != null && model in catalog.ids) {
                "Found ${catalog.ids.size} models. ${catalog.hint} Select one using -PdorsalModel=ID."
            }
            println("Model discovery passed for $model")
            val planner = RemotePlanner(client)
            var core = 1
            var extra = 0
            for (path in listOf("chat/completions", "responses")) {
                val config = AgentSettings(Provider.CUSTOM, model, endpoint = "$base/$path")
                println("POST /v1/$path")
                for ((question, expected) in questions + additional) {
                    val selected = try { planner.select(question, config) } catch (e: PlanningFailure) {
                        println("Check  $question  ${e.hint}")
                        continue
                    }
                    val match = selected.toSet() == expected
                    if (match) {
                        if (questions.any { it.first == question }) core++ else extra++
                    }
                    println("${if (match) "Pass" else "Check"}  $question  $selected")
                }
                val draft = try {
                    planner.blueprint("Make an LG TV remote named Lounge with only the Power button.", config)
                } catch (_: PlanningFailure) { null }
                val valid = draft?.type == ForgeType.REMOTE && draft.profile == TvProfile.LG &&
                    draft.buttons == listOf("Power")
                if (valid) core++
                println("${if (valid) "Pass" else "Check"}  LG remote with Power only")
            }
            val totalCore = 1 + 2 * (questions.size + 1)
            val totalExtra = 2 * additional.size
            println("Core $core/$totalCore, additional $extra/$totalExtra")
            check(core == totalCore && extra == totalExtra) { "Some model results did not match. Review the checks above." }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
