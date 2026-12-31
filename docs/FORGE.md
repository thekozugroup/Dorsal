# Forge

Forge is for creating, validating, reviewing and uploading files to Flipper storage. Saving or exporting a blueprint creates a file only. A separate **Emulate on Flipper** action can load a saved TV remote or NFC note into the appropriate RPC app after you confirm its review. Use the main chat for other approved Flipper actions and readings.

Tap the hammer in the center of the navigation bar. A blueprint is an editable version of a file. You can create and save one before pairing a Flipper. A connected chat and the demo also recognize Forge requests.

![Forge, TV blueprint, QR editor and the Flipper review screen](forge.png)

## Make something

| Try this in Forge or chat | Check the preview | Where it goes |
| --- | --- | --- |
| Make an LG TV remote with volume and mute | Volume up, Volume down, Mute | [Infrared](TV.md) |
| Make a QR code for https://example.org/visit | Scan the preview with another phone | [QRCode](CARDS.md) |
| Create an NFC note that says Meet at the west entrance | Check the spelling and byte count | [NFC](CARDS.md) |

You can also start with a template. Choose a brand and buttons or enter the message directly. Tap **File preview** and scroll down to see the destination, byte count and generated file. Use a unique name up to 30 characters long. Start with a letter or digit. The extension comes from the template.

Templates run directly on your phone. To check a server, [type a Forge request](PRIVATE_SERVERS.md#check-that-the-model-can-use-a-tool) and look for the provider name. **Prepared on this phone** means the local parser handled the request after the provider failed.

* **Save blueprint** keeps an editable copy on your phone. Reopen it from **Saved blueprints**. Duplicate a saved item to keep the original while editing. Delete removes only the phone copy.
* The **download arrow** exports the compiled file through Android's file picker. The folder or cloud destination you choose gets a separate, readable copy.
* Choose **Connect by USB** or **Connect by Bluetooth** if you are offline. A connection leaves your blueprint open for review. Tap **Send by USB** or **Send to Flipper** to write this version to the SD card. Changing the copy on your phone leaves the card untouched.
* **Try sending in demo** only previews the hardware action. Saving, deleting and exporting on your phone are real in demo mode too.
* Before a real upload, Dorsal shows the exact path, byte count and file contents. Nothing is written until you confirm that review. Editing the blueprint, changing settings or conversations, switching links or disconnecting cancels the review.
* **Emulate on Flipper** is available for a TV remote or NFC note while connected. Dorsal first checks that the exact blueprint file is already saved on the Flipper by size and MD5, then asks for a separate confirmation. If you confirm, it starts the fixed RPC app, waits for the app to report that it started, and loads the remote or card once. It never loads a different saved file. **Stop** ends that session and waits until the Flipper reports the app idle.
  * NFC notes require the compact RPC NFC app at `/ext/apps/NFC/nfc.fap`. The acknowledgement does not prove that a physical reader read the card or that the card's configuration area is written.
  * TV remotes require the RPC Infrared app at `/ext/apps/Infrared/infrared.fap`. Loading a remote sends no infrared. A separate approved **Press IR Remote volume up/down** action sends the button request; Dorsal reports only the Flipper acknowledgement, not a TV or garage response.
  * The app or draft must still match the review. Editing, settings changes, disconnecting or pressing Stop cancels the flow. If the exit acknowledgement arrives while the Flipper is still closing the app, Dorsal waits briefly for the app loader to report idle.

## Revise on the phone

Use **Revise on this phone** to make successive local edits without provider requests. Examples include “Rename it to Den_2”, “switch to LG”, “remove power”, “add volume up and mute”, “set text to Hello”, and “replace text with https://example.org/visit”. Recent accepted exchanges stay in memory until you close the blueprint. BadUSB scripts are not revised by this field and are never saved to the phone blueprint archive.

With a provider configured, **Ask [provider]** handles requests that refer to the current QR code, NFC note, or TV remote, including several edits at once. It sends the current blueprint fields and your new request, not the exchange history or Flipper data. A valid proposal lists the changed fields. Choose **Apply changes** to update the editor or **Discard changes** to keep the existing draft. Saving or uploading still takes a separate action, and uploading still requires review.

If the provider reaches a context or reply limit, Forge keeps the draft and request unchanged. Shorten the request, or use **Apply** for a local edit.

Use **undo that** to restore the previous valid draft after a conversational edit. Undo works on the phone, even if you press **Ask [provider]**. It does not change saved, pinned or uploaded files. Manual changes, switching blueprints and changing settings clear the undo step.

## BadUSB scripts

Choose **BadUSB script** in Forge to enter a name and script text. Dorsal validates the name, size and script structure locally. The editor says clearly that it only saves a `.txt` script to `/ext/badusb`. Review shows the full path, byte count and exact script; confirm to upload it to Flipper storage. Dorsal does not run the script or inject keystrokes.

## Use a USB cable

The same editable templates, file preview, export, saved blueprints and pinned transfers work over either connection. The USB path uses the Flipper’s serial RPC interface. It needs a data cable and Android USB host support. See [USB setup](USB.md) for firmware requirements, checks and recovery. No Flipper app package or ready-made script is included.

## Use the physical buttons

Save a blueprint and choose **Pin to Flipper**. Open Flipper controls. In the physical menu choose the Forge entry, press **OK**, and check the folder and full filename. Press **OK** again to send, or **Back** to return. The phone also records the result in chat. Demo mode uses the on-screen buttons. The pin lasts for the phone session. Stop controls to change a pinned file.

On the Flipper, exit controls and open the appropriate app. For a saved TV remote or NFC note, you can also use **Emulate on Flipper** as described above. The QRCode app must be installed separately. Using an infrared remote or an NFC card requires compatible hardware; physical acceptance remains open. The stock and Momentum file formats were reviewed against source.

## If sending stops

Keep other apps and computers from editing the SD card during transfer. Dorsal checks space and the target folder, creates the folder if needed and refuses a filename already present. Firmware has no exclusive create operation, so another writer could still create the same name between the check and the write.

After the final acknowledgement Dorsal compares the saved length and the firmware's file checksum with the generated bytes. A lost link can leave a partial or complete file. Check the card before retrying. Dorsal never repeats an interrupted write automatically. Back or Stop can prevent a pending write. Once writing starts, neither action can undo it.

## What stays on the phone

The archive keeps up to 40 blueprints in app-private preferences excluded from Android backup. It has no additional encryption. Keep credentials and private information out of cards and filenames. Uninstalling clears local data.

Templates and the default **On device** parser work offline. With a cloud provider, submitting a new Forge prompt sends its text and a single function definition, `make_blueprint`. The response proposes editable fields. Dorsal constructs and checks the file locally. The provider receives no saved collection, device data or earlier conversation automatically. If initial drafting cannot reach the provider, the phone can try the local parser. The demo always uses the phone parser. Closing the editor clears its exchange list; requests originating in device Chat remain subject to Chat history settings.
