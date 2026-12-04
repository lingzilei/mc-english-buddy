# Manual checklist

Things automated tests cannot cover. Tick an item only after you have actually done it, and record the model and date.

## English practice with OpenAI

- [ ] In a disposable world configured for English practice, speak one English and one Chinese line using OpenAI recognition. Check the transcript and confirm the optional Chinese hint is visible in chat and silent in narration.
- [ ] In that world, send an indistinct recording and check the repeat prompt. Speak clearly and verify the next line reaches the companion. Simulate a connection interruption and check that the prompt describes the service failure.
- [ ] Play a push-to-talk reply and an unsolicited spoken line. Check subtitles above the hotbar from audio start through the fade, then use Stop speaking and leave the world during playback. Toggle Show subtitles and verify it controls both synthesized subtitles and Live captions while the voice indicator remains visible.
- [ ] Select OpenAI Realtime with Cedar. Compare it to Cedar in live chat and confirm one full clip plays per utterance. Disconnect the test client's provider connection during separate recognition and synthesis attempts. Check for one retry hint per attempt, and that the original attempt produces no local speech or delayed playback.
- [ ] Start Live voice in a disposable single-player world. Change from day to night or let a zombie come within eight blocks while staying outside the danger warning threshold. With the mic quiet, verify the changed snapshot alone triggers no speech. Then ask Max what just changed and check the spoken answer against the world.
- [ ] With Show subtitles on, say a short phrase in Live. Check that your words appear above Max's reply with a dimmer, localized “You” label and that each line clears on its own. Say two short phrases in succession, then close Live while your words are still displayed and check that they clear immediately. Repeat with Show subtitles off and check that neither line appears.
- [ ] With Show subtitles on, check that each reply of the companion starts with its name in gold and that its words are white, while your Live line is dimmer grey and still easy to read. Rename the companion and check that the next subtitle uses the new name. Check that the weak-network warning has no name. In the advanced Voice settings, switch off the name tag and change a subtitle colour to `#55FF55`, press Save, and check that the change shows at once.
- [ ] In the same Live session, ask Max to follow you and verify that the companion actually follows. Ask what the companion is carrying and compare the answer with its inventory. Check that each answer appears in game chat and plays once. Close Live and hold the voice key to confirm that the regular voice reply is audible again.
- [ ] In a disposable world with a Simplified Chinese interface and an English companion, give an exact follow order by voice. The system line is Chinese and the spoken confirmation is English. Leave a plan waiting for a decision and check that its spoken and written notices use plain words, with at most one follow-up.

- [ ] With a controller, open Pause → Companion control → Summon. Address Max at over 256 blocks and from a different dimension by chat, push-to-talk and Live.
- [ ] With stereo headphones, walk to both sides of Max while a synthesized reply plays, and travel beyond the set range or into another dimension. Check that the reply comes to the centre and remains audible. Adjust subtitle linger and fade in advanced Voice settings and check the displayed durations.
- [ ] Force sustained packet loss in a disposable Live session and check that the settings page and game HUD show only the network condition while Live remains connected.
- [ ] With a slow cloud voice, start Live, stay silent until a quiet reminder starts synthesizing, and close Live before it plays: the reminder must not play after the Live indicator clears. Then stop the bridge process while a closing notice waits for the microphone: after about ten seconds the game's audio returns and the notice is not read.
- [ ] Install the mod and the Live bridge that will ship together; the bridge times its echo filter from the game's playback reports, so an older mod or bridge cannot pass this check. On real open speakers, start Live and stay silent: both quiet reminders are read once each in the companion's voice while the reminder subtitle stays, Live does not show a reminder as your words or answer it, and Live closes at second 300 with the closing sentence played once after the Live indicator clears. Start again and say "I'm here" while a reminder is halfway through: Live keeps your answer and the session continues. On a headset check the same.
- [ ] During Live, end the voice page's process without letting it report leaving. Within about ten seconds the game reads the lost-page closing notice out loud and the Live indicator clears; press Share twice and a new Live session opens.
- [ ] Keep talking in Live until the session changes segment: no game notice appears, small talk about a task that is still waiting is not repeated, and that task's result is spoken in the new segment.
- [ ] With Live open in a disposable single-player world, open the inventory, a crafting table and a furnace, sleep in a bed, die once, open the pause menu with Esc and switch to another window for a few seconds. In each case the Live indicator stays on and the microphone stays held. Tap Share twice inside a screen: Live neither closes nor reopens, and a double tap back in the game still closes it. Say "follow me" with the inventory open and check the companion follows; say it in the pause menu and check it runs once you resume. With Live closed, double-tap Share inside a screen or with the window out of focus: Live does not open. Quit to the title with Live open: it closes.

## Providers — "Test connection" for each preset

- [ ] In a disposable client profile, export and re-import settings with the guide disabled. Save and check that `coach.enabled` stays false in the saved server settings. Rename the guide's model profile, switch the active profile back to the work model, and check that `coach.profile` carries the new name.

| Preset | Model | Date | Result |
|---|---|---|---|
| `openai` | | | [ ] |
| `openai_compat` | | | [ ] |
| `anthropic` | | | [ ] |
| `gemini` | | | [ ] |
| `ollama` | | | [ ] |
| `opencode_zen` | | | [ ] |
| `command_code` | | | [ ] |

## End to end with a real provider

- [ ] In a fresh birch forest, ask by voice for a stone tool set for yourself and one for the companion. Check that one batch gathers the shared demand of 18 cobblestone and 14 sticks, the companion ends with one of each tool, and exactly one of each is handed to you after it climbs out. Check the transcript and verified per-item results; no individual material-plan or inspection call is needed when the supplied facts are sufficient.
- [ ] In that order, temporarily block the owner's approach during a strict handover: the companion keeps its inventory and reports the blocker, then completes the handover without duplicating an already delivered tool when the route opens. With a no-safe-return setup, confirm it refuses the descent, keeps its cargo and reports the route failure before claiming delivery is under way.
- [ ] "/friendai summon", then "сделай мне каменные инструменты" in a real session with a provider: the companion makes them, walks over, drops them at your feet and says the job is done without asking whether to hand them over; the goal's delivery criterion is confirmed by the drop and is not repeated as unconfirmed in the next replies.
- [ ] Ask it to mine 20 stone for tools and watch it leave the pit: it does not pillar up on the stone it just mined — it digs out or says the cobblestone is reserved, and the stone is still in its bag afterwards.
- [ ] `/friendai summon`, then "Friendai, mine 3 logs" next to trees: reply in chat, logs chopped, drops collected, result reported.
- [ ] The same in Russian ("Friendai, добудь 3 дерева"): the companion answers in Russian.
- [ ] With the provider unset or offline, say "стоп" (or "stop") out loud while a job runs: the job ends at once and the reply is the ordinary stop line, with no model request.
- [ ] "Friendai, chop that tree" next to a tall tree: it is felled from the lowest log up, the logs are collected and the result is reported.
- [ ] In a forest, ask for a wooden pickaxe: one tree is felled completely before the next is touched, and no half-cut trunk is left behind.
- [ ] In a forest, ask for a set of stone tools and time the first dig: the companion mines stone instead of first crafting a wooden pickaxe from the scarce logs, and the first dig lands within a few seconds.
- [ ] In a savanna with only acacia and no oak, ask for stone tools: the companion uses the acacia logs at hand instead of walking away to find oak.
- [ ] Observe a tree, wait about five seconds, then ask it to chop the tree: the recent sighting is still used.
- [ ] Fill the companion's inventory, then ask it to chop one log: the log stays in place and the reply says the inventory is full.
- [ ] `search_resource` with `#minecraft:logs`: it inspects its surroundings first and only travels when nothing is in sight.
- [ ] "Friendai, quickly, three logs from that tree": exactly three logs are cut and the task finishes.
- [ ] A log cabin or wall next to the companion is not felled by "chop a tree".
- [ ] "Friendai, mine that diamond ore" on the rim of a lava pool: it places one block under the ore first, the diamond is collected, and the block is taken back afterwards; with `mining.protectDrops` off it mines straight away.
- [ ] "Friendai, chop the tree next to me" while the companion stands elsewhere: the tree at your position is felled, not the one at the companion.
- [ ] The same in Russian ("Friendai, сруби дерево рядом со мной"): the companion answers in Russian and fells the tree.
- [ ] Changing the model in the settings screen and saving: the next reply uses the new model (`/friendai status`).
- [ ] "Friendai, drop all your cobblestone and then mine 3 logs": the companion adds both actions to its queue and reports the plan result.
- [ ] A plan that cannot finish (e.g. mine a block that is not nearby): the companion explains the blocked step and repairs the queue with `queue_edit`.
- [ ] A real provider drives a 20+ step plan and moves or reprioritizes a pending job while it is running.
- [ ] A failed step produces a plan decision event and the companion repairs it with `queue_edit` without resending the whole plan.
- [ ] Give a two-kind order ("bring me ten oak logs and then build a three-block wall") with a real provider: the world log shows one `route.decision` naming an `owner_order` subject, then `plan.request` and `plan.delivered` with a plan id and a duration, and the first reply already works from the queued plan instead of one tool call at a time. With the provider unreachable, the same order shows `plan.failed` and `plan.fallback`, and the companion carries on without claiming a plan exists.
- [ ] With a real provider, ask for a simple order with enough supplied context that does not trigger the preliminary planner. Expect one `llm.request`, one queued plan and a visible acknowledgement. Separately test a complex order: preliminary planning is allowed, but no duplicate plan is added. Test missing context: the model plans the steps itself. Force an invalid plan (a step naming an unknown or forbidden tool): the planner's rejected reply reaches the model once, no second planner request is sent, and the companion carries on. Check first-turn voice and a later turn after a controlled speech-delivery failure.
- [ ] With a real provider and `agent.plannerMode` set to `always`, a simple one-step order still shows a `plan.request`; back on `auto` the same order answers without one.
- [ ] With a real provider slower than the 40 s `plannerTimeoutSec` default, the planner call is retried once and then the turn continues without a plan and reports the fallback instead of hanging; when every attempt times out, the companion says the planner did not answer in time rather than blaming the API key.
- [ ] While a real provider is drafting a plan, press **Stop**. Check that no draft is queued and that no further planning retry is sent for that turn.
- [ ] Reload a world mid-plan: ready work resumes, and a job whose tool disappeared reports that it needs repair.
- [ ] `queue_show` remains readable with 50+ jobs and truncates long arguments and results.
- [ ] A fight and a starving entry each interrupt the running queue job and resume it afterwards.
- [ ] Cancel a build with `queue_edit cancel`: scaffold cleanup finishes before the next job starts.
- [ ] "Friendai, do your own thing" (and "займись своими делами"): free time starts, the companion names an activity within a minute and works on it.
- [ ] Over one in-game day of free time with a real provider, the chosen activities are sensible (food when hungry, better tools, smelting, farm tending) and do not repeat a failed one right away.
- [ ] At night with no home in the current dimension, free time starts the shelter reflex: it builds from carried materials or lights a safe spot and waits; it does not repeat an exposed resource search.
- [ ] Mine a few blocks near the base, then leave free time on: the mine it remembers does not stop it chopping trees or mining around that spot.
- [ ] Tell it to build a small shelter with no coordinates while trees stand nearby: the floor lands on the ground, not on a canopy.
- [ ] With a repeated free-time blocker, the owner hears one concise translated report, the status/history still names the blocker, and the same failure does not produce a report burst; a different blocker is reported once.
- [ ] A blocked queued step remains visible after its question is coalesced; the same blocker is asked about again only after five minutes, while a new blocker can be raised immediately.
- [ ] In a Russian owner session, free-time reports and the away summary use the owner's locale; language-profile metadata does not become an ambient small-talk topic, and a direct owner question still gets a reply during social quiet time.
- [ ] With a storage place and a full bag, the companion unloads like with like and keeps its tools and food.
- [ ] An owner order during free time runs first; free time resumes about a minute after the owner goes quiet.
- [ ] Leave the companion idle for five minutes: it says it will get on with its own things and starts free time.
- [ ] Log out during free time and log back in: the "While you were away" summary arrives once.
- [ ] Ask for a routine ("every morning feed the cows and mine ten logs"): `set_routine` accepts one phase or interval, `list_routines` shows the next due in game ticks, and the menu's **Routine** row shows the same.
- [ ] Let the phase arrive: the routine's plan enters the normal queue, the companion does the work, and exactly one outcome line appears. Repeating ticks and a restart do not repeat the work or the line.
- [ ] Give an owner order just before the routine is due: the order runs first, the routine waits, and it starts after the order is gone.
- [ ] Move time past a routine window with the server off (or `/time set` forward): the missed occurrence is skipped, not replayed; moving time backward does not fire it twice.
- [ ] `cancel_routine` clears the routine and stops its plan; `list_routines` then says there is no routine.
- [ ] Disable autonomy while a routine plan is running: the plan finishes at its safe boundary, one paused line appears, and no new occurrence starts. Re-enabling resumes the timetable.
- [ ] Check the Routine row in each of the eight shipped languages; long routine names and status text stay inside the panel.
- [ ] The Settings tab's free-time switch toggles it and shows the current activity (or "choosing an activity" while the director decides), in both UI languages.
- [ ] Tell the companion "don't follow me" while free time runs: it stops walking after you, keeps working, and the Toggles tab shows "Following: off" after a relog. "Follow me" switches it back on.
- [ ] Ask it to circle a slowly walking cow and then a point behind a wall: the moving ring keeps the cow inside the
  orbit, and the obstructed one reports how many waypoints it covered instead of claiming a full lap.

## Smartness and quiet

- [ ] With a real provider, "Friendai, mine 3 logs" next to trees, operator Log tab open: a `set_goal` with a `has_item` criterion, then `facts: +3 ...`, `all criteria confirmed: call finish_goal`, `finish_goal` and one completed-work outcome; nothing claims done before the criterion holds. Record it if no goal is set at all.
- [ ] Ask for a 3×3 stone platform with no stone in the bag: the reply names what is still missing (an `unmet:` or `not proven yet:` line in the log), the goal stays open, and a second trip finishes it.
- [ ] With a real provider, ask for "one stone tool set for each of us" and then claim it is done after one tool: the completion is refused and names the missing tools. Hold a stone axe before the order and repeat: the pre-existing axe is not accepted as the new hand-over.
- [ ] Deliver four planks, pick up only two: the log and the goal distinguish the partial pickup from the share the companion still keeps, and a "do I have two planks?" follow-up is answered from the owner's own inventory.
- [ ] Queue an order that cannot start any more (ask for a delivery, then take the companion's trust away or remove the item it needs): the Tasks list gets one failed row for that job with the reason, the companion mentions it on its next turn, the world is unchanged, and the next queued order still runs.
- [ ] Queue a delivery the owner walks away from (four of eight wheat handed over, then out of reach): the blocked-plan line names the failed step and the counted three of eight with five left, the Tasks tab row repeats those numbers, and the next order asks only for the missing share.
- [ ] Start "mine 15 logs" and say "stop" as the first log is cut: the log shows one cancelled task, no tool call follows, and the reply is one line rather than a report of every step.
- [ ] Leave and rejoin mid-plan: the job resumes, the result is reported once on return, and the server log prints an `Execution restore:` line only for what was rejected.
- [ ] `/friendai freetime on`, stay within hearing and quiet for a recorded hour: `/friendai freetime status` shows the shifts, and the log records how many repeat a recent activity and whether a failed shift was retried.
- [ ] Keep ambient speech on and stay near and silent for twenty minutes: one `social activity:` line appears with ordinary, urgent, held, dropped and owner-message counts, and an ignored question is not asked again within the backoff.
- [ ] With free-time autonomy enabled and no urgent journal entry, ambient speech does not open a neutral “what next?” turn; a new urgent journal fact can still be delivered.
- [ ] Keep ambient speech on, stand near the idle companion with a few logs in the backpack and stay quiet for five minutes: at most two guide lines arrive, each suggests one next beginner step that matches the backpack (or nothing is said), none arrives within 30 seconds of either of you speaking, and none arrives while a hostile mob is close.
- [ ] Sleep in a bed: the companion says once that it remembered home there and the Places tab shows `home` at the bed; sleep in another bed and `home` moves with one more line. Walk into a village: one line about `village`, and walking its other streets adds nothing.
- [ ] Fresh world: the companion stays silent before the owner writes. After the first message establishes the owner's language, any retained journal event is spoken once in that language; later neutral openers use the same learned language.
- [ ] Ask for one multi-item outcome in one sentence ("mine 32 iron ore", "milk three cows", "store two stacks of cobblestone"): the companion issues one tool call carrying the count and reports the partial or complete result, not one call per item.
- [ ] Ask for "a full set of stone tools" beside a single wood species the player did not name: the plan starts from the finished tools, gathers that nearby wood, and never asks for a species the world does not have or counts logs, planks and sticks by hand.
- [ ] Let one queued step fail (for example a craft with a missing ingredient): the next reply retries or replaces that step and keeps the rest of the plan, instead of cancelling the plan and repeating the completed steps.
- [ ] Watch a step like that fail in the Tasks tab: while the retry waits, the row shows both the countdown and the last failure, and the failure is still there when the row turns ready.
- [ ] Open the companion menu → **Retry** after a failed or stopped task: the button names that task, one click queues it again, and the Tasks tab shows the new row. After a successful task the button is off, and a click that arrives after the companion moved on to another job is refused with a one-line notice instead of repeating the wrong work.
- [ ] Carry water bottles, nether wart and blaze powder to a brewing stand and ask for a strength potion: the companion brews it, reports one potion and the ingredients spent; asking again at a stand that already holds an awkward potion skips the first step instead of repeating it.
- [ ] Start a stronghold search while carrying an eye of ender: one eye is spent and the next search is steered, but the answer never names a stronghold coordinate until its markers are actually seen.
- [ ] Two players, two companions: at a meeting point, offer 6 oak logs from A to B and decline once (nothing moves), then offer again and accept (A keeps the rest, B receives exactly six, a second accept fails). Move one companion away before accepting: the transfer is refused and items stay with A.
- [ ] Ask the companion to find a village with a bell or another visible structure marker: the answer names the marker evidence and the budget, and never claims a position it did not see. Ask for a structure in the wrong dimension: one typed refusal naming the dimension.
- [ ] Walk 300 blocks away at a small view distance: follow, `go_to` and approach should cross the loaded edge in one journey, wait for the chunk ticket instead of teleporting, and release it on cancellation.
- [ ] Open the companion menu → **Map** after walking around: cells appear only where the companion actually went, water is accented, a site from a remembered place is marked, and opening the tab never shows unexplored ground as empty. Open it in all eight languages and check the label and footer fit.
- [ ] With **Stream replies** on, ask for a long answer and press **Stop speaking** in the middle: playback stops and no later sentence plays. Turn it off: the whole reply is buffered locally before the first word. Interrupt the connection mid-answer: exactly one "reply was cut off" toast, no duplicated sentence.
- [ ] Repeat the quantity request in Russian and open the menu in both UI languages: the reply and the labels follow the language, the log evidence stays English, and the criterion is still checkable by its guard.
- [ ] With a goal open and a task running, the Overview, Tasks and Feeling tabs agree with the log: the task line, the history entry and the criterion (not proven → met) are the same state after Done and after a relaunch.
- [ ] With a real provider, hold a shield in the off hand, wear two pieces of a set and leave one slot empty, then ask "what do I have in my other hand?" and "am I wearing a chestplate?": the answer names the off-hand item, the pieces it can see and the empty slot, and after stepping behind a wall it says it cannot tell what you carry.

## Companion controls

- [ ] Pause from the menu's Control tab: a running job stops, the button reads Resume, and Resume continues the same job.
- [ ] Pause, quit to the title and rejoin: the button still reads Resume and no new work starts until it is pressed.
- [ ] The Control tab names the hold while nothing runs: "Paused by you" after the menu pause, "Owner away" for a companion whose owner is not in the game, and "In combat" while it fights. Releasing the hold removes the row.
- [ ] Send it on a long walk and interrupt it mid-route with an urgent order (or let a mob attack it): the companion stops where it stands instead of sliding on, and when the urgent work ends it continues the walk from that spot and reaches the destination once.
- [ ] `/friendai pause` and the menu button agree in both directions.

## Companion feeling tab

- [ ] Open the companion menu and the Feeling tab: mood and the bond line render in both UI languages, and the goal with its criteria appears once a goal is set.
- [ ] Finish a job the goal required: the criteria line changes from "not proven" to met without reopening the menu.
- [ ] Join as a guest: the tab shows the mood only, never the bond, the reasons or the goal.

## Companion display

- [ ] Turn on the **Outline** switch in the companion menu's Settings tab: walk more than 12 blocks away or stand behind terrain and the companion's body is outlined, each limb included, and it disappears when you are close and in view. It is off in every world until you turn it on.
- [ ] Press the unbound **Companion outline** key in Controls, assigned by you: the action bar confirms on or off, the settings switch follows, and the switch survives a restart of that world.
- [ ] Start a new world with the same client while this world's companion is outlined: the new world's companion is not outlined.
- [ ] Stand where another player's companion is present: it is never outlined.
- [ ] Turn **Show the mood mark** off: the mark above the companion's head disappears; turn it back on and it returns.
- [ ] Hit your own companion: it shows a displeased mark. Let a creeper come close: it shows a worried mark after about half a second, and calm returns a second later.

## Accessibility and the smallest screen

- [ ] Open the settings screen with the keyboard only: Tab and Shift+Tab reach the search field, the Basic/Advanced switch, the category rail and every option, and Enter activates the focused control.
- [ ] Open the companion menu with the keyboard only: Tab and Shift+Tab reach the category rail, the selected tab's controls and Done in that order, Enter or Space activates the focused control, and the focused control shows the focus outline.
- [ ] Set GUI scale to the largest value and open the screen at a 320×240 window: no tab, label, tooltip, search field or button is clipped, and the page scrolls.
- [ ] Open the companion menu at GUI scale 4 on a 320×240 window and visit every tab: the rail scrolls instead of dropping entries, the Settings tab scrolls to its last switch, and no button, label or switch is drawn over Done.
- [ ] Read the screen with a screen reader: every option announces its label and its tooltip, and the mood and bond lines in the Feeling tab are announced as text.
- [ ] Read the companion menu with a screen reader: every rail entry announces its name and whether it is selected, and each Settings switch announces its own setting with On or Off instead of only On or Off.
- [ ] Check contrast of the menu well, the search field placeholder and the disabled buttons against both the light and the dark GUI background.
- [ ] Try the screen as a non-operator client and confirm the read-only Server tab is reachable and says the same message in both UI languages.

## Settings screen

- [ ] Open the screen in both UI languages: no tab, label, tooltip or button clips at GUI scale 4.

  `./gradlew runClientGameTest` checks every settings field and the companion menu in all eight languages at GUI scale 4, keyboard navigation, integrated-server operator permission changes, and a loopback dedicated connection with scripted audio, skin transfer and a voice reconnect. `./gradlew runClientGameTest -Dfriendai.gametest.noOptionalMods=true` checks the negotiated menu with YACL and Mod Menu disabled. CI runs both modes using a virtual display. `UiContrastTest` measures the menu colour pairs. A person still checks screen-reader announcements, native speech, physical audio devices and the LAN connection.
- [ ] Visit every tab: Provider, Companion, Chat, Planning, Tasks, World, Trading, Resources, Free time, Memory, Mining and Voice each open and keep their values.
- [ ] In Planning under Advanced, **Planner mode** offers `auto`, `off` and `always`; pick `always`, save, reopen and confirm it is kept, then switch back to `auto`. **Planner retries** accepts 1–4 and is labelled as total send attempts. The automated client test does not open these two rows.
- [ ] Trigger a validation error.
- [ ] Reset one option and undo it.
- [ ] Reset a whole category and then everything: each value returns to its shipped default in the draft, a category reset leaves the other categories' edits alone, and Save is still required.
- [ ] Switch the profile dropdown and confirm its fields reload: provider, base URL, model, temperature and max tokens match the selected profile.
- [ ] Open the screen as a non-operator client (read-only view): the only server tab says "These settings are configured on the server."
- [ ] Open it with YACL absent and confirm the mod still runs from the config files: hand edits apply with `/friendai reload`.

## Movement debug work sets

- [ ] Enable Debug as an operator; verify a large tree shows NEXT, pending and done logs, with totals that remain truthful when more than 256 cells are planned.
- [ ] Inspect a vein, farm plot, build, exploration route and resource search; verify the whole task-owned work set appears beyond the single current target.
- [ ] Confirm route break/place obstacles remain visible when the work-set cap is reached, and cell labels stay limited to each set and its NEXT cell.
- [ ] Check readability and frame rate while facing the work set and while looking away; distant cells should be culled, and cells behind the camera should stay visible.
- [ ] Toggle the overlay while the world is still loading or the server is busy: the row says **Waiting for the server…** until data arrives, and a rejected switch does not turn the row on.
- [ ] Run an excavation order: the region's cells, the current cell and any catch platform appear while it digs.
- [ ] Run an excavation into a deep shaft where the next cell cannot be reached by walking: after a stall it digs safely down one cell, at most three times per task, and then fails with a clear reason instead of waiting out the timeout.
- [ ] Disconnect and reconnect as an operator; the saved preference should restore after support/operator state arrives. Verify a non-operator receives no debug stream.

## Voice

- [ ] With the local Live bridge and wake word enabled, open Live while a local transcript acknowledgement is pending. Confirm that the Live indicator stays visible and the local mic stays closed. Close Live while the bridge still holds the mic and confirm the waiting indicator stays visible until release.
- [ ] On a real microphone, try Test recording during Live and the Live shortcut during Test recording. The active recording continues and the next mode can start after the device is released. Close Live and start push-to-talk as soon as the device is released. A later Live status leaves the recording indicator visible.

- [ ] Settings → Voice → Download `base`: progress toasts, then "Installed".
- [ ] "Test recording" recognizes English speech.
- [ ] "Test recording" recognizes Russian speech.
- [ ] Hold **V** in a world and say "mine two logs": the chat shows the voice line, the companion replies and does it.
- [ ] Wake word off by default: no listening indicator, the microphone stays closed, and pressing **V** still works.
- [ ] Enable the wake word and arm it: the HUD shows the listening state, the 5.5 MB bundle downloads once, and saying the chosen phrase starts recording; the post-wake transcript follows the configured local/cloud route.
- [ ] Say a different phrase near the armed client: no turn, no chat line, and the detector re-arms after the cooldown.
- [ ] Disarm, open a screen, disconnect, press **V**, or let the companion speak while armed: monitoring stops/defers, and a late or cancelled detection sends no turn. Confirm pre-wake audio is not written under `<game dir>/friendai` or uploaded.
- [ ] Hold **V** while speaking: the capsule is centered horizontally above the hotbar, its dot pulses and the bars follow your voice; after release the waiting dots animate while transcribing.
- [ ] No microphone / no model: the HUD shows a hint and nothing else breaks.
- [ ] Local recognition with each Whisper model (`tiny`, `base` and `small`).
- [ ] **Parakeet V3**: download 671 MB from the settings row, confirm the row shows the size, 25 languages and CC BY 4.0, then record a clip in a language it lists and get the expected transcript. Select Japanese: recording is refused with the unsupported-language message and no model is started.
- [ ] **Nemotron 3.5**: download 682 MB, hold **V** and watch a partial transcript appear before release; release produces exactly one turn. A press shorter than 0.3 s produces no turn. With the language set to `auto` a Russian clip is recognized, and with an unsupported language the row explains why.
- [ ] **GigaAM v3**: download 232 MB, record Russian and see punctuation and capital letters from the model; a language other than Russian or `auto` is refused before recording.
- [ ] Interrupt a model download (close the game mid-download), restart: the previously installed model still records, and pressing **Download model** again finishes the new one without touching the old.
- [ ] Replace one byte of an installed model file without changing its size: the next recording reports "no model" instead of crashing, and redownloading repairs it.
- [ ] Settings → Voice → Recognition in each of the eight shipped languages: the row shows name, download size, languages, mode and licence without overlapping, and Save/Cancel/Reset keep the selected id.
- [ ] OpenAI recognition with a real key (default model `gpt-transcribe`).
- [ ] Groq recognition with a real key (default model `whisper-large-v3`).
- [ ] Yandex recognition with a real key and folder ID; a language it does not support shows a clear message.
- [ ] A local OpenAI-compatible recognition server (custom base URL, no key) transcribes.
- [ ] Settings → Voice → Synthesis → a local voice → **Download voice**: progress toasts every 10%, then "Voice installed"; the license line matches the voice.
- [ ] Every catalog voice (Irina, Dmitri, Lessac, LibriTTS-R, Alba) downloads and speaks.
- [ ] **Test voice** plays the sample through the selected output device; the volume slider changes how loud it is.
- [ ] With "Speak while the reply is arriving" on, a long reply starts its first sentence before the rest arrives; turn it off and the whole reply is spoken after it completes.
- [ ] With speech emotions enabled in Voice settings, compare an ordinary greeting with an urgent warning in OpenAI Realtime. Then listen to one sentence with two distinct emotions. Check that no words are lost at the join, the mood mark changes when the second clip starts, and danger and combat still take priority. Turn the option off, save and repeat with the original delivery and mood behavior. Check that a peer without speech emotion support still receives the reply.
- [ ] In a world, a chat reply is spoken once (not once per chat line); the output device and speed settings take effect.
- [ ] With "Speak replies addressed to other players" off, a reply to another player stays silent; on, it is spoken too.
- [ ] OpenAI with a valid key speaks a reply. A wrong key shows one error toast and no storm; speech stays idle until the settings change.
- [ ] ElevenLabs with a valid key and voice id speaks a reply.
- [ ] Yandex with a valid key, folder ID and voice speaks a reply.
- [ ] A local OpenAI-compatible server (custom base URL, no key) speaks a reply.
- [ ] Pressing push-to-talk during a reply stops it; the **Stop speaking** keybind (Controls → Friendai) does the same; nothing is recorded while a reply plays.
- [ ] A reply that begins just as push-to-talk is pressed is cut off instead of playing into the recording (the audio device takes a moment to open).
- [ ] The synthesis volume slider set to 0 stays muted after saving and reopening the settings screen.
- [ ] A base URL pasted with leading or trailing whitespace is accepted, shows ready and works.
- [ ] Pressing push-to-talk while a screen is open during "Transcribing…" neither loses the transcript nor leaves the HUD stuck.
- [ ] Changing a speech setting while a reply is being synthesized: saving does not freeze the screen, and the next reply uses the new setting.
- [ ] Leaving the world stops the audio and rejoining speaks again; the client config keeps the enabled setting.
- [ ] Every Recognition and Synthesis label is translated in both English and Russian, including the provider, engine and voice names.
- [ ] After a cloud request and a wrong-key request, `logs/latest.log` contains no API key.
- [ ] Spatial speech on: a reply is louder and clearer on the side the companion stands; walking away fades it to silence at the hearing radius.
- [ ] Turning the head during a reply moves the balance smoothly and at once: no steps, clicks or audible delay.
- [ ] Voice output set to **Simple Voice Chat** without that mod installed: replies sound exactly as with **Built-in**, and `logs/latest.log` has no error.
- [ ] With Simple Voice Chat installed, its first-run setup finished and its voice chat connected, Voice output set to **Simple Voice Chat** and spatial speech on: a reply comes from the companion's position, fades to silence at the hearing radius, and the log shows `Creating audio channel` with the companion's UUID. **Test voice** still plays through the built-in output.
- [ ] The same with Sound Physics Remastered added: the voice reverberates in a cave and is muffled when a wall stands between you and the companion; in the open it sounds dry.
- [ ] During a long reply through Simple Voice Chat, the **Stop speaking** key and push-to-talk cut it off within a fraction of a second; several sentences in a row play without gaps, overlaps or a `Full playback buffer` warning.
- [ ] Disabling voice chat sound in Simple Voice Chat, disconnecting its voice server mid-session, or a fresh profile where its first-run setup was never finished, moves the next reply to the built-in output instead of silencing the companion.
- [ ] Chat and voice at 40 blocks from the companion get no reply and the "too far" notice.
- [ ] Two replies from different companions in a row each sound from their own position.
- [ ] A mono output device still fades with distance (no crash, no panning).

## Multiplayer

- [ ] LAN with two clients: each player has their own companion; addressing by name reaches your own companion when it is within 32 blocks, otherwise the nearest other companion within that radius.
- [ ] Two clients open the companion menu at once while both companions work nearby: each menu still refreshes about every half second, the server tick stays smooth, and closing one menu does not stall the other.
- [ ] A guest next to another player's companion chats with it; asking it to act is politely declined.
- [ ] `/friendai trust <guest>`: the guest's request now runs; `/friendai untrust` takes effect on the next message.
- [ ] `/friendai trusted` and the trust messages read correctly in English and Russian.
- [ ] Restart the server: the trusted list survives (`<world>/friendai/memory/<uuid>.json`).
- [ ] A guest spamming the companion is throttled; the owner is not.
- [ ] Three players, one companion: the owner types a chat reply and both guests see the chat line, the nearby guest hears the speech and the distant one does not; the owner then talks by push-to-talk and neither guest receives the transcript, the reply or any speech; a nearby guest speaks while the owner stays silent and the `social activity:` line counts a guest message without an owner message.
- [ ] Dedicated server: edit `config/friendai-server.json`, run `/friendai reload` as an operator, behaviour changes.
- [ ] The settings screen on a client connected to a dedicated server shows "These settings are configured on the server."

## Companion creative mode

- [ ] Singleplayer world owner enables creative from the Toggles tab with cheats off; creative abilities work, but `execute_command` still follows normal command permissions and cannot run privileged commands.
- [ ] On a dedicated server, an operator owner can enable and disable creative; a non-operator owner and a guest cannot enable it, and a guest cannot change another owner's mode.
- [ ] Revoke the owner's operator status while creative is active: new creative-only tasks stop, but the owner can still turn creative off.
- [ ] Creative preference survives dismiss/resummon, world save/reload and companion dimension transfer.
- [ ] At narrow and wide GUI scales, the switches on the Toggles tab stack without overlapping and each shows its state; stale snapshots and unavailable permission show the correct disabled state and tooltip.
- [ ] Fire, drowning, falls, ordinary attacks and hunger do not affect a creative companion; toggling does not heal or refill food.
- [ ] The companion breaks permitted bedrock instantly without drops or XP; a protected or blacklisted block stays intact.
- [ ] Place a block and use an item in creative: materials and durability are not consumed or duplicated; the same interactions consume materials normally after disabling creative.
- [ ] Build a blueprint without materials; denied protection checks still stop placement. A guest or trusted player's ordinary build/obtain request does not gain free materials.
- [ ] Create stackable and non-stackable registered items for self and a nearby owner; a full inventory reports the remaining count, cancellation stops later batches, and owner logout/operator revocation blocks further batches.
- [ ] Fly up/down and across a gap around walls and ceilings; the route does not cross unloaded chunks or world bounds. Stop, dimension transfer and mode exit leave no stale movement or no-gravity state.
- [ ] Disable creative while airborne and above a void: bounded landing or its safe timeout finishes, then survival gravity and damage rules apply.
- [ ] `execute_command` runs allowed teleport/time/weather commands from the companion; `@s` is the companion, and `give`/`enchant` can target only the owner.
- [ ] `execute`, `function`, `schedule`, unknown roots, malformed commands, unregistered item/effect ids and non-owner targets are rejected without claiming success.
- [ ] In dedicated-server testing, revoke operator permission or disconnect the owner between queueing and dispatch; the command is rejected and does not continue from a stale entity after teleport/removal.

## Memory

- [ ] With a real model: tell the companion your name and where your base is; it calls `remember`, and after a server restart it still knows both.
- [ ] Say "call me Boss" and "I like redstone" in chat without asking it to remember: both appear as facts in the Memory tab (the language row too after a few messages), and forgetting the language fact makes the next reply follow the per-turn language rule again.
- [ ] A guest tells the companion something about themselves; `/friendai memory list` shows it; the guest cannot make it remember things about the owner.
- [ ] A guest asks "what do you know about my friend's base?": the companion does not reveal the owner's or world facts.
- [ ] `/friendai memory forget <id>` and `/friendai memory clear world` work; messages read correctly in English and Russian.
- [ ] Settings → Memory → off, then `/friendai reload`: the companion no longer remembers; `/friendai memory` says memory is off.

## Memory retrieval

- [ ] `memory.retrieval` is `off` by default: the prompt uses the ordinary bounded memory block and no derived index is written.
- [ ] Set `memory.retrieval=lexical`, reload, and ask a question whose words appear in one remembered fact: that fact is selected, the block says it is a word match rather than meaning, and no unselected fact is rendered.
- [ ] Ask as a guest: owner-private facts are never selected or embedded; only facts the guest may see can appear.
- [ ] Forget the selected fact, then ask again: it is not retrievable, and the next request rebuilds the index without its vector.
- [ ] Delete or corrupt the memory file's derived section: the owner's facts stay readable and the prompt falls back without an error.
- [ ] Restart the server: a valid index is reused; a stale or unknown-version index is rebuilt or ignored, never trusted blindly.

## Places

- [ ] "Remember this as home": `remember_place` stores it; `/friendai place list` and the Places tab show it, and after a server restart it is still there (`<world>/friendai/places/<uuid>.json`).
- [ ] "Where is the wheat farm?": `find_place` lists it with its coordinates and, in the same dimension, the distance; `go_to_place` then walks there and the visit count grows.
- [ ] Mine or build at a new spot with auto-registration on: one place appears per site rather than one per block, and working the same site again refreshes that place's geometry instead of adding a second one.
- [ ] Mine at least 16 blocks in one dig with auto-registration on (`places.autoMineMinBlocks`): a `MINE` place appears, labelled after the block dug (e.g. "cobblestone"), while a dig of a few blocks leaves the book untouched.
- [ ] Remember a place in the Nether, return to the Overworld and ask the companion to go there: `go_to_place` refuses, saying the place is in `minecraft:the_nether` and that it cannot cross dimensions.
- [ ] Fill the book to `places.maxPlaces`, then ask to remember one more: the tool refuses and says to forget one first; renaming an existing place still works.
- [ ] `/friendai place add`, `info`, `rename` and `remove` work for the owner, and their replies read correctly in English and Russian.

## Portal travel

- [ ] Stand in the Overworld with 10 obsidian and a flint and steel, no lit portal within 16 blocks, and ask the companion to travel to the Nether: it builds and lights a frame, walks into it, arrives safely, and `find_place` shows a `return portal` place in the Overworld.
- [ ] Remove or rename that place, then travel again: the companion does not recreate or rewrite it silently and falls back to the nearest portal.
- [ ] Ask for the End: one typed refusal naming the unsupported route; no blocks are placed and the companion does not move dimension.
- [ ] Cancel the task while it walks or builds: navigation stops, no turn is sent, and no chunk lease remains held.
- [ ] Repeat the trip after a restart or the companion's death: the recorded anchor is still used and the destination landing is revalidated.

## Companion control menu

- [ ] Esc in a world: the companion icon sits in the icon row next to the other icons, has a tooltip, and looks right at GUI scales 1-4 and in both languages.
- [ ] The button opens the menu; Done returns to the pause menu; Esc closes it.
- [ ] Overview tab: Summon, Teleport to me, Dismiss and Stop work and the status block follows them within about half a second.
- [ ] Toggles tab: creative mode, auto respawn, free time and the operator's movement overlay each show their current state and change it without a reload.
- [ ] Under Advanced Companion settings, save a custom respawn delay, timeout and threat radius. Reopen the screen and check all three values. In a fresh test world, let the companion die near a hostile, then clear the area and confirm it returns after the delay. Turn auto respawn off and check that the next death notice includes `/friendai summon`.
- [ ] The mod's own settings screen (Mod Menu → Friendai) and the Toggles tab are separate things; no tab is called Settings, and switching a companion switch never opens the settings screen.
- [ ] Opening the menu while the companion is walking does not stop it: it and the world keep running. Pressing Done closes the menu.
- [ ] Closing the game or losing the connection with the menu open does not leave the companion frozen: it works again after the next connection.
- [ ] Summoning or auto-respawning a companion while its menu is open gives a companion that does not start working until the menu closes.
- [ ] The companion inventory window and the menu can be open in turn without the companion staying stuck after both are closed.
- [ ] Tasks tab: a finished task shows up in the history with its status; scrolling works.
- [ ] Log tab (operator): messages, tool calls and errors appear live; kind filters work; Copy puts the visible lines on the clipboard.
- [ ] Debug tab (operator): perception text is shown; "Show prompt" shows the system prompt; Send reaches the companion; Run executes a tool (empty arguments = `{}`) and shows up in the log as "Manual".
- [ ] Dedicated server as a normal player: Overview, Toggles, Tasks, Memory, Places, Appearance and Traders tabs; as an operator: all nine (Log and Debug appear too).
- [ ] The companion menu keeps its window, rail and content inside the screen at every GUI scale (1-4) and after resizing; the title does not overlap the window and Done stays below it.
- [ ] Single player with cheats off: the host still sees the Log and Debug tabs (the world owner counts as an operator). Same on a LAN world for the host, not for guests.
- [ ] A server without Friendai: the icon is greyed out with an explanatory tooltip.
- [ ] Another mod that changes the pause menu layout: the button still appears and nothing crashes.
- [ ] Memory tab at GUI scales 1–4 in English and Russian: nothing overlaps, long facts wrap or scroll.
- [ ] Tell the companion something with a real model while the Memory tab is open: the new fact appears within a second.
- [ ] Add, edit, forget a fact; editing a guest's fact removes the "from" mark.
- [ ] Clear asks "Sure?" and only clears on the second click.
- [ ] Trust toggle on an online stranger; the trust shows up in `/friendai trusted`.
- [ ] Memory turned off on the server: the tab shows the notice and the trust toggle still works.
- [ ] On a dedicated server, a non-operator sees the Memory tab and only their own memory.
- [ ] Memory tab → Personality: pick each preset, press Save, and the next reply changes tone; the tab shows the **Custom** badge.
- [ ] Type your own text (up to 300 characters) and Save; reopen the world: it is still there. Reset brings back the server default and removes the badge.
- [ ] Personality pane at GUI scales 1–4 in English and Russian: presets, box and buttons do not overlap.
- [ ] Two players with their own companions set different personalities: each companion keeps its own.
- [ ] Places tab: remembered places appear as cards with the kind badge, name, label, dimension and position, visit count and, in the same dimension, the distance; the newest change is first and the list scrolls.
- [ ] Places tab: select a row, type a new name and press Rename; the row and the status line update and the new name works in chat. A name another place already uses shows the error in the status line and changes nothing; the field refuses an empty or over-long name before the request is sent.
- [ ] Places tab: Delete asks "Sure?" and removes the place only on the second click; the row disappears and the status line names what was forgotten.
- [ ] Places tab at GUI scales 1-4 in English and Russian: badges, rows, the rename field and both buttons do not overlap, and every label is translated.
- [ ] Places turned off on the server (`places.enabled: false`, `/friendai reload`): the tab shows the notice instead of rows.

## Debug overlay

- [ ] Toggles tab operator button reads **Отладка** / **Debug** and enables/disables the overlay.
- [ ] Mining and long navigation show the route plus colored break/place targets; labels remain readable while moving the camera.
- [ ] Build/place, crafting table, furnace, collection and farm tasks show the active block action with a distinct color and label.
- [ ] A queued multi-step plan shows the current action and the next two pending steps in queue order.
- [ ] Turning the overlay off, disconnecting, losing operator status or having no companion clears the HUD and all world markers.
- [ ] Mine a block behind the companion and fly a leg: the torso and head turn to the work instead of keeping the last walk's heading, and the HUD **Face** line shows the claiming source, the wanted and the actual yaw/pitch in both UI languages.

## Companion inventory window

- [ ] Shift+right-click the companion as its owner: a 184x254 window opens with six equipment slots, its 27 inventory slots and your own inventory; the companion stops where it is.
- [ ] Open the window while it is walking or swimming: the body stops at once and does not slide on, and after you close the window it carries on from there.
- [ ] Take items and put them back; shift-click both ways; a helmet only fits the head slot and the hands take anything.
- [ ] Another player shift+right-clicks the companion: only the action-bar line "Only the owner can open the companion's inventory." appears and no window opens.
- [ ] Walk more than 8 blocks away with the window open: it closes, and the companion carries on with what it was doing.
- [ ] `/friendai inventory` opens the same window; with a real model, "show me your inventory" makes the companion open it.
- [ ] A survival companion shows ten hearts and ten food icons in two separated groups, the experience bar under them and the level beside the model; a creative one shows no hearts and no food, and the bar and level stay where they were.
- [ ] Dedicated server, GUI scales 1-4, English and Russian: the panel, slot sprites and labels line up, the armor column, model, hands and the label above your inventory have visible gaps, and nothing overlaps.

## World lifecycle

- [ ] Companion death: inventory drops and the owner gets a message; `/friendai summon` creates a new one.
- [ ] Leave and rejoin the world: the companion is still there; a Stay task is restored.

## Resource mining and exploration

- [ ] Walk past an exposed resource without starting a brain turn: `known_resources` reports it only after sight; a sealed or occluded resource stays unknown.
- [ ] Query a remembered site after it has been covered: the result is historical with age/uncertainty, not a promise of remaining supply; the query does not load a distant chunk.
- [ ] Ask for a remembered resource: the companion visits its saved approach, verifies with fresh sight, then replans before mining.
- [ ] Ask for `search_resource` on a surface resource: it checks bounded deterministic viewpoints and reports a find only after direct sight; repeat the same goal and verify its budget does not reset.
- [ ] Ask for `strategy=cave` without a recently observed open descending entrance: it refuses departure and does not turn toward unseen ore.
- [ ] Observe an open descending entrance with a visible interior wall, then request `strategy=cave`: the companion routes to that observed interior point, searches by direct sight, and returns without treating the entrance itself as a resource.
- [ ] Seal the visible opening or wait for its evidence to expire: a cave search refuses departure until a qualifying entrance is observed again.
- [ ] Ask for `strategy=mine` with and without a durable pickaxe and 16 torches: it refuses departure when unprepared, respects the excavation cap, and reports a find only after direct sight.
- [ ] Restart during a resource search: the active search is reported interrupted and does not resume or excavate automatically.
- [ ] With expeditions disabled (the default), request an expedition: it is refused. With chunk loading disabled, verify no expedition ticket is held and search stops at the loaded frontier.
- [ ] Ore under the companion's feet: it moves to a dry supported side stance before breaking the ore and collects the drop.
- [ ] Buried same-level ore: it tunnels horizontally through allowed blocks; a shorter existing dry passage is preferred.
- [ ] A descending staircase, including a turn: walk back through it without breaking or placing any more blocks.
- [ ] Lava or water revealed while excavating: mining stops before another unsafe block is broken; the crack overlay clears.
- [ ] Pause or resume mining after changing nearby blocks: each pending break and move is checked against the current world.
- [ ] Deep ore beyond the excavation budget: the companion leaves the ore untouched and reports that the search limit was reached.
- [ ] Default ore navigation blacklist: an explicitly requested ore is still extractable, while blacklisted corridor blocks stay intact.
- [ ] Fill the companion's inventory before mining ore: it stops before breaking the target and reports that the inventory is full.
- [ ] "Dig a 3x3 tunnel 20 blocks forward": `excavate` opens the whole corridor in one call, collects the drops, and reports the broken count.
- [ ] "Dig a shaft down until you hit something interesting" with lava below a cell: that cell stays, the rest continues, and the companion never stands in lava.
- [ ] "Excavate this area but leave the chest": the chest survives and the summary names it as skipped; `containers:true` is needed to break it.
- [ ] Stop an excavation midway and reload: if a checkpoint was written, it resumes without re-mining the cells already taken; otherwise it reports that the job was not resumed.

## Blocks and containers

- [ ] "Put all the cobblestone in the chest" and "bring me 5 iron from the chest": the companion walks to the chest, the lid opens, items move, the result is reported.
- [ ] "Light up this cave": torches appear on the floor in dark spots.
- [ ] "Open the door" twice: the second time the companion says it is already open.
- [ ] Dedicated server, non-op owner: asking the companion to place or break a block inside spawn protection fails with "is protected".
- [ ] With a claim/protection mod (if available): the companion cannot place, use or break blocks in someone else's claim.

## Crafting

- [ ] "Make me a stone pickaxe" with cobblestone and logs in the companion's inventory: it crafts planks, sticks, a crafting table, the pickaxe, and takes the table back in the open.
- [ ] The same next to your base (bed and chest nearby): the crafting table stays.
- [ ] "Make 16 torches" with coal and logs.
- [ ] "Make an iron pickaxe" without iron: the companion says what is missing (get_recipe) instead of failing silently.

## Furnaces and cooking

- [ ] "Smelt all the iron" with a full stack: the companion loads furnaces, is free meanwhile, later says the furnace is done and collects when asked.
- [ ] "Cook the food" at the base with a smoker: food is cooked and collected.
- [ ] A long job, then a world reload: the result is still in the furnace and "collect the smelted items" finds it.
- [ ] The companion never burns tools or boats unless told which fuel to use.

## Survival and combat

- [ ] Give the companion iron armor: it wears it and the armor renders in first and third person.
- [ ] A night with zombies in defensive mode: it fights what attacks you or it, not everything around.
- [ ] "Guard me": it attacks hostile mobs near you; "be passive": it stays out of fights and runs.
- [ ] It eats when hurt and tells you when it is retreating without food.
- [ ] While eating, the companion raises the arm holding the food and lowers it afterwards, like a player.
- [ ] PvP server: "attack <player>" from the owner works when PvP is on and is refused with "PvP is off here" when the pvp gamerule is false; a trusted non-owner cannot order it.

## Hunger

- [ ] A long session of mining and fights: the companion eats on its own and never starves.
- [ ] Empty inventory with the owner near: it asks the owner for food instead of wandering off.
- [ ] Empty inventory with the owner far away: it goes to get food by itself.
- [ ] Starving with no food and no reaction: the auto food quest starts on its own.
- [ ] Throwing food to it works: the companion picks it up and eats it.

## Farming and animals

- [ ] "Look after the farm": the companion harvests and replants for 10 minutes and fills the chest next to the field.
- [ ] Mixed farm with partial seeds: the `plan_farm` text matches what `farm` then does.
- [ ] "Tame that wolf for me": the wolf becomes your pet and follows you, not the companion.
- [ ] "Bring the cows into the pen": cows are led on leads and tied to the fence.
- [ ] "Go fishing" by a river: catches arrive, the rod wears out.
- [ ] Honey from a hive with a campfire below; a hive without one is refused.

## Fire

- [ ] "Put that fire out": the companion walks over, pours a bucket, the fire goes out, the bucket comes back and no water is left behind.
- [ ] It catches fire (lava, a nether walk) and douses itself before burning down, then carries on with what it was doing; the chat line arrives once.
- [ ] You catch fire next to it: one line in chat and it puts you out; when you are far away it does not come running.
- [ ] A lit campfire it is cooking on stays lit, and a nether portal next to the fire is untouched.

## Obtaining items

- [ ] Fresh world, "get me an iron pickaxe": the companion explains the trip, digs down safely, smelts, crafts and hands over the pickaxe; progress events arrive along the way.
- [ ] At a base with iron in a chest: it takes the iron instead of mining.
- [ ] "Get diamonds, but don't wander off" (explore=false): it reports what is missing instead of digging.
- [ ] The first obtain call on a large modpack: note how long the drop index takes (log line "Indexed drops …").

## Building

- [ ] "Build me a small house here": the companion picks a generator, previews the outline (END_ROD for 10 seconds), then builds it block by block.
- [ ] A custom blueprint from the model, such as a well: it reads blueprint_help, previews, then builds.
- [ ] The preview outline is visible only to the owner, not to other players.
- [ ] A chest on the site: the preview lists "the site isn't clear: minecraft:chest at …" and the build is refused.
- [ ] A roof-only preview of a half-built house: the outline covers only the roof, and the material line bills only the roof blocks that are still missing.
- [ ] Preview a house with "clear_site": false on grass: the preview lists the dirt as "the site isn't clear", and the same call without it says "to clear".
- [ ] Preview a site, walk ten blocks away, then say "build what you showed me": the build starts at the previewed site, not where the companion stands now.
- [ ] Stop a house halfway, then ask for it again with the roof only: it finishes the roof and leaves the walls and floor as they are. Repeat the original request with `"clear_site": false` over grass: it reports the dirt instead of clearing it. Ask it to turn the same half-built house: it refuses and names the facing already built.
- [ ] "Save this design": save_blueprint, then list_blueprints shows it and a build_structure by name builds it again.
- [ ] "Build this village house here": list_blueprints with a query finds the template id, then build_structure with "structure" builds the vanilla house.
- [ ] A tall tower (8+ blocks): it is built using scaffolding, and the dirt/cobblestone pillars are removed afterwards.
- [ ] A blueprint with a wall torch on a wall built in the same pass: the torch ends up on the wall, never in mid-air, and the wall goes down first whichever layer it is in.
- [ ] A gable or pyramid roof: the corner stairs turn the right way, the ridge goes down on a temporary block, and no scaffold is left when the build reports success.
- [ ] "Clear this plot": vegetation and snow are gone, a water source is taken with a bucket, and a chest, lava and a protected block stay and are named in the result.
- [ ] build_structure with parts ["floor"] on a house blueprint: only the floor is placed and the result names the part.
- [ ] A lantern hanging under a beam is placed after the beam; a door's upper half appears from the lower half and is never counted or placed twice.
- [ ] Save and reload the world mid-build: the build resumes where it stopped and finishes.
- [ ] Missing materials with "gather": the companion obtains them with obtain_item instead of failing, then builds.
- [ ] A survival wall goes up at a player's pace (about five blocks a second) with the block visible in the companion's hand and the arm reaching forward; in creative the same wall still goes one block per tick, and the block stops showing in the hand a moment after the last one. Check the label and tooltip of "Build pace (ticks per block)" in English and Russian.

## Special structures

- [ ] "Build an iron golem" with 4 iron blocks and a carved pumpkin in the bag: the T is built and the golem appears; with no pumpkin the request is refused up front, naming the pumpkin.
- [ ] "Build a snowman" with 2 snow blocks and a carved pumpkin: the snow golem appears.
- [ ] "Make a nether portal" with obsidian and flint and steel: the frame is built and lit; without flint and steel the plan reports it.
- [ ] A fifth golem next to four existing ones is refused (structures.maxNearbySpawned) and the reason is spoken.
- [ ] A site inside spawn protection or on a server claim is refused before anything is placed.
- [ ] Stand in the footprint while it builds: the companion waits or reports the entity in the way, and nobody is moved by force.
- [ ] In the End a nether portal is refused; golems still work.

## Player view

- [ ] Ask a real model: "break the block I'm looking at" / "the one I'm standing on" / from behind a wall (it should say it cannot see you, not guess).

## Pathing

- [ ] Walk around a village: movement looks natural (no jitter on block edges, jumps land).
- [ ] "Mine that tree": the companion pillars up beside a real tree in a forest.
- [ ] A ravine between it and the owner: it bridges over with material it carries or gathers on the way.
- [ ] A hillside with stone behind dirt: it tunnels to the stone and mines it.
- [ ] Two companions pathing at once: no visible server lag.

## Pace

- [ ] Follow on foot, sprint away: the companion runs and drops back to walking; "run" / "slow down" change it.

## Trust by voice

- [ ] Say "Friendai, Bob is my friend now" by voice: the "Trust Bob?" message appears with buttons; say "да" and Bob can make the companion act.
- [ ] Do the same with the [Confirm] button instead of the voice answer; [Cancel] and "нет" each leave trust unchanged.
- [ ] "Friendai, Bob is no longer my friend" asks to stop trusting and only applies after confirmation.
- [ ] Wait a minute without confirming: the request expires, the message says so, and the companion is told.
- [ ] Both messages and buttons read correctly with the game language set to English and to Русский.

## Localization

- [ ] Walk through the settings screen, commands, HUD and key bindings with the game language set to English: no raw keys anywhere.
- [ ] The same with the game language set to Русский.

## Chunk loading

- [ ] The owner walks beyond view distance: the companion keeps working, and `/forceload query` stays unchanged.
- [ ] Stop the server while nobody is near the companion, restart: it resumes its saved task at its last position.
- [ ] Dismiss the companion, restart: no companion chunk is loaded.
- [ ] `companion.chunkLoading.enabled: false` in `config/friendai-server.json`, `/friendai reload`: the companion unloads when the owner walks away.
- [ ] The companion follows the owner through a nether portal: the old dimension's chunk unloads and the new one stays loaded.
- [ ] Ask it to "go to the nether through the portal" beside a lit portal: it walks into the frame, vanilla moves it, and it reports arriving in `minecraft:the_nether`. With no lit portal within 16 blocks it says so instead of walking off.

## Experience

- [ ] The companion picks up experience orbs near it and its level and bar appear in the companion menu, in English and in Русский.
- [ ] With a real provider, ask the companion to enchant an item at an enchanting table: levels and lapis are spent and the item is enchanted.
- [ ] With a real provider, ask it to repair, combine or rename an item at an anvil: the levels are spent and the result stays in its inventory.
- [ ] With a real provider, ask it to strip an enchanted item at a grindstone: the enchantments go and its experience grows.
- [ ] Save and reload the world: the companion keeps its level and progress.

## Companion skin and name

- [ ] Appearance tab: type a new name and press **Rename**; the name tag, the Overview tab and chat replies use it, in English and in Русский.
- [ ] Appearance tab: **Choose a PNG file...** with a real 64x64 skin; the companion changes for you and for a second player on a LAN or server.
- [ ] A skin chosen by Minecraft username (wide and slim accounts) applies with the right arm model.
- [ ] A skin from an `https://` link applies; an `http://` link, a non-image link and a 128x128 image each show an error and change nothing.
- [ ] **Slim** / **Wide** switch the arm model of the current skin; **Reset** restores the default look.
- [ ] Dismiss and summon, then save and reload the world: the skin and the slim flag come back.
- [ ] Worn armor still looks right on a slim companion (known gap: armor keeps wide arm shapes).
- [ ] On macOS and Linux the file dialog opens, or the tab says that no dialog is available.

## Live agent evaluation

- [ ] Run `./gradlew test --tests "*LiveScenarioRunner" -Dfriendai.live=true -Dfriendai.live.config=<path to friendai-server.json>` on the configured provider and read `build/eval/<timestamp>.md`.
- [ ] Compare the report with the previous one: requests per scenario must not grow, and no scenario may start to fail.
- [ ] Run `FRIENDAI_LIVE_CONFIG=<path to friendai-server.json> ./gradlew runGameTest -Dfabric-api.gametest.filter='friendai-gametest:live_*'` on the configured provider; read `build/eval/live-<timestamp>.md` and `.jsonl`. Every scenario must have a row, failures must stay visible, the stop scenario must show `late tool call: none`, no new task rows and `logs carried 0` after the production Stop request while the provider reply was late, and the unreachable-stone scenario must show the block untouched with an explicit refusal.
- [ ] Compare the live rows with the previous run: note the provider/model, seconds, spoken text, tool evidence and outcome-review counts. A pass with a changed scenario or seed is not comparable; record the change.

## Goals, planner and initiative

- [ ] With a real provider say "build a small house and bring me ten logs": the companion records a goal (check the Mission block in the Debug prompt), a plan is queued and it reports once when done.
- [ ] Make a step fail on purpose (take away the materials): the next event carries facts and a diagnosis, the companion tries one different remedy, and after `agent.maxReplans` failures it asks you for help.
- [ ] Kill the companion with a goal active and let it respawn: the goal is still there.
- [ ] Ask a plain question ("where are you?") with `agent.toolRouting` on: it answers without walking anywhere; ask for work afterwards and it still has its tools (check `request_tools` in the log if it needed one).
- [ ] Read `build/tool-payload-report.md` from a full `./gradlew test` run, then talk to the companion: a greeting or a task update must answer from the reading tools alone, an order must still queue its plan without asking for a group, and an order in a language without an intent file (German, French) must either route correctly or unlock the missing family with `request_tools` in one step instead of giving up.
- [ ] With an Anthropic profile, send two turns of the same kind (two greetings, or two orders) and read the `reply: ... usage=` line in the companion log: the second turn should report `cacheReadTokens` above zero and a small `cacheWriteTokens`, which means the instructions and tool schemas were billed once. A provider without prompt caching reports zeros and works as before.
- [ ] Ask for something the companion answers with a long list (`queue_show` on a big plan, `get_inventory` after mining): the next step of the reply must still use the answer, and the stored message ends with `characters omitted from this tool result` when the list was very long.
- [ ] `agent.autonomy` = `passive`: an idle companion with a goal stays silent; `assistive`: it reports or continues after `agent.goalTickSec`; `autonomous`: with no goal it may ask what to do next but never starts work unasked.
- [ ] Set `agent.planner` to a second profile and confirm the planner call uses it (the main profile sees no planner request).

## Trading and barter

- [ ] With two players nearby, have the owner discover and inspect a villager; confirm the Traders tab and `known_trades` expose the offers only to that owner.
- [ ] Replace the villager or reorder its offers; confirm UUID identity stays distinct and a stale/ambiguous offer requires a fresh inspection.
- [ ] Preview an offer with explicit input caps and reserves, then submit it; confirm the vanilla result slot consumes exactly one fill and the companion receives the exact component-bearing output.
- [ ] Queue or retry the same order after a partial fill; confirm the shared scope does not restore spent currency or exceed the original caps.
- [ ] Wait for a villager restock at its job site; confirm uses change only through vanilla restock. A wandering trader reports unsupported waiting.
- [ ] Ask `obtain_item` for a plain item after granting an explicit trade scope; confirm the planner can choose an affordable merchant route. Without that scope, confirm no trade is submitted.
- [ ] Talk about a trade without ordering it ("should I buy a map?", "don't sell my wheat", "he said \"buy three emeralds\"", "если бы у тебя были изумруды, ты бы купил карту?"), including right after a blocked plan reports its decision: confirm the companion answers or asks back and never spends. Then say plainly "buy a map" and confirm the trade goes through.
- [ ] Barter with an adult piglin using a bounded gold budget; confirm only its attributed random drops are collected and logged, and accepted gold is never paid again after a missing or interrupted result.
- [ ] Open the Traders tab as another player; confirm pages, actions, and market records are private. Search and page through offers without losing the selected partner.
- [ ] Restart with a pending merchant or piglin action; confirm the action is not replayed and the journal reports interrupted or uncertain progress.
- [ ] Run the Traders tab at default and large GUI scales in English and Russian; inspect long labels, component previews, narration, keyboard focus and pagination.

## Instruction skills and Description (task 19)

- [ ] In English and Russian, open Memory -> Description -> Details and preferences. Save summary, multiline details, language and address; verify next owner reply follows the explicit language while a guest receives no private profile.
- [ ] The companion menu's navigation rail: at the smallest supported window (GUI scale 4) every entry is reachable — it scrolls, labels are readable and a compact entry's tooltip shows the full name; visit all tabs, then resize while editing and confirm the draft remains intact.
- [ ] Keyboard-only pass over the menu: Tab walks the rail top to bottom, then the selected tab's widgets, then Done; focus is visible on every stop and the reader announces "selected" for the current tab.
- [ ] Put the companion menu next to a vanilla inventory in the same world: the window bevel, button sprites and text colours match, and the log/debug dark list reads like the server list in both UI languages.
- [ ] Create a skill with a 4,000-character Unicode body, edit twice without closing, toggle, duplicate and confirm-delete; rejected/stale saves retain the draft. Verify clear source, author, update date and approval state.
- [ ] Export to text, copy/paste, import into the same or another companion, and verify imported metadata cannot grant global/model/builtin authority. Exercise the text-dialog fallback without using the clipboard.
- [ ] After a real goal or failed free-time shift, inspect a proposed model procedure, approve/reject it, and confirm only approved guidance appears next turn. Restart the world and confirm records, approvals and hourly allowance survive.
- [ ] On a dedicated server without YACL, exercise /friendai skills list|show|create|edit|duplicate|delete|enable|disable|approve|reject|import|export and /friendai description show|set|clear|language|address. Confirm global operations require operator permission.

## Diagnostics incident bundle

- [ ] Ask for a stone tool, let it run, then run `/friendai diagnose`. The bundle contains `manifest.json`, `events.jsonl` and `incident.md`; the manifest names the flush status and any partial reason, and the report pairs each execution's start and end or says `NO TERMINAL`.
- [ ] Stop the companion mid-task and run `/friendai diagnose` again: the report shows the cancellation, not a success, and the last progress line names the phase.
- [ ] Open the operator Log tab while a task runs: rows carry `trace=`/`execution=` before the phase text, timestamps, freeze and copy keep working, and a missing parent appears as `unresolved` rather than as a guess.

## Planner JSON and failure diagnostics (TODO 27)

- [ ] OpenAI Chat: capture one redacted planner request/reply and its finish_reason; verify response_format=json_object and actionable owner failure text.
- [ ] OpenAI Responses: capture one redacted request/reply and status/incomplete_details; verify text.format=json_object.
- [ ] Anthropic Messages: capture one redacted request/reply and stop_reason; verify prompt-only JSON guidance (no unsupported JSON-mode field).
- [ ] Gemini: capture one redacted request/reply and finishReason; verify responseMimeType=application/json.
- [ ] Ollama: capture one redacted request/reply and done_reason; verify format=json.
- [ ] In both GUI languages select the planner profile, planner mode and planner retries, save/reload, and confirm the effective model in free-time status and operator debug. With a malformed reply verify one actionable chat line, shift end/backoff, and a bounded redacted operator planner entry. Confirm model-facing logs never expose the raw planner reply.

These live provider and GUI checks were not performed by the automated implementation. Keep API keys and personal prompts out of captured samples; retain only short operator-local excerpts. The live report records only provider/model, scenario evidence, spoken text and tool names; inspect a transcript before sharing it.

## Self-knowledge: transcript, log and memory compaction (TODO 21)

- [ ] Talk to the companion, restart the world, then ask what you talked about: `recent_chat` returns both sides from before the restart.
- [ ] Let the companion die and respawn, then ask the same question: the conversation is still there.
- [ ] After a failed task ask "what happened?": the companion reads `read_log` instead of guessing.
- [ ] Fill a facts book to its cap with near-duplicates, ask the companion to tidy its memory: it shows a dry run first and applies only after you agree; promises survive.
- [ ] Open the Memory tab in both GUI languages: "Recent chat" lists the last lines with the companion labelled, and "Clear chat" needs a second click and reports how many lines it cleared.
- [ ] As a guest and as a trusted player, ask the owner's companion for the owner's chat and log: both are refused; a trusted player can read only their own conversation.
- [ ] Lower `memory.transcriptRetentionDays` / `transcriptMaxEntries` in the server config, reload, and confirm old lines disappear from `recent_chat`.

These checks need a real provider and the GUI; the automated tests use a scripted model and did not exercise the Memory tab rendering.

## Interface languages (TODO 47)

- [ ] Switch the game to each of `de_de`, `fr_fr`, `es_es`, `pt_br`, `zh_cn` and `uk_ua`; open the companion menu, the YACL settings screen and the HUD at GUI scale 4. Confirm no button, tab, tooltip or toast clips, the language switcher READMEs open, and the companion still answers in the owner's language.

## Structured logs (0.193.0)

- [ ] Open the **Logs** category in all eight languages: the level dropdown has four values, the limits accept a value, Save writes the file, Cancel discards and Reset restores defaults.
- [ ] Press **Open log folder** on Windows, Linux and macOS: in a singleplayer world it opens `<world>/friendai/logs`, in the menu or on a remote server it opens `logs/friendai`; the folder contains `README.md`; without a desktop the button does nothing and the game keeps running.
- [ ] In the companion menu's Log tab press **Pause**, let the companion work, then **Resume**: the frozen list does not change while paused and new lines appear after resume.
- [ ] On a dedicated server run `/friendai logs path` as the owner and as an operator: the owner gets their own subtree inside the world, the operator the world's tree; `/friendai logs level detailed` changes the file content and survives a restart.
- [ ] Load two saves in a row in singleplayer: each world's tree under `<world>/friendai/logs` holds only its own records, `<gameDir>/logs/friendai` keeps the client tree plus `index.jsonl` (one line per world load and close), the pre-change files at its root stay untouched, and `logs_search` in the second world answers nothing from the first.
- [ ] `/friendai logs prune` removes old files and never the active one; `/friendai logs export` writes a bundle whose `summary.txt` contains the `logs:` path.
- [ ] Set the level to `normal`, let a turn and a task run, and confirm the files contain no prompt, reply or tool-result bodies; switch to `detailed` and confirm they appear; check that configured API keys are `***` in both.
- [ ] After a failed task ask "what happened?": the companion uses `logs_search` and reports ids and causes instead of guessing.

## Grounded speech (TODO 84)

- [ ] Ask for work that will be refused (for example a block you are not allowed to break): no "on it" or other start claim precedes the refusal, and the next line says what happened.
- [ ] With an OpenAI-compatible streaming provider, ask a casual question and confirm the first sentence is heard before the answer finishes; then give an action order and confirm nothing about starting is heard before the result.
- [ ] Run a two-step plan and confirm the owner hears one line at the plan's end rather than one per successful step; a failed or blocked step still speaks.
- [ ] Correct an order mid-task and answer a companion question: the correction is acknowledged once and the question is not repeated after it is answered.

These need a real provider, a microphone or a live world; the automated suite used a scripted model.

## Request budget and plan acknowledgement (TODO 85)

- [ ] With a small local model (or a profile whose model the table does not know), talk for a long session with many tool results: the companion keeps answering, earlier finished exchanges fall out of context, and the current order is never lost.
- [ ] Send one enormous chat line on that profile: the companion answers with a single "request too large" line and no provider error appears in the log.
- [ ] Ask for a plan-worthy order and stay silent: the plan is acknowledged once and work starts without a second model round trip; a question or a mixed "how are you? also dig here" still gets its own reply.

These need a real provider and a long session; the automated suite used scripted models.

## Recent conversation across a reload (TODO 86)

- [ ] Talk to the companion, then restart the server (or dismiss and re-summon it) and ask a follow-up that only makes sense with the previous exchange ("and the other one?", "where were we?"): it answers from the last few lines you actually heard.
- [ ] Open the memory tab and clear the conversation, then ask the same follow-up: the cleared lines are unknown to it, and a fresh conversation starts.
- [ ] Join as a trusted player and then as a guest after an owner conversation: neither hears the owner's lines, and a guest's own earlier lines are not restored.
- [ ] Load a second world in singleplayer: the first world's conversation is not mentioned there.

These need a live world and two players; the automated suite used a scripted model and a live transcript book.

## A pointed block stays with the order (TODO 132)

- [ ] Look at a block, type "break this block" and look at a different block the moment you send it; with a slow provider the companion still mines the first block and leaves the second alone. Repeat with push-to-talk.
- [ ] Look at a block, say "mine this block", then replace that block with another kind before the companion starts: it reports what is there now, mines nothing and leaves the replacement standing.
- [ ] Send "break this block" and step through a portal before the job starts: it says the block is in the other world and digs nothing here.
- [ ] Give only coordinates ("mine the block at X Y Z") and check that call still mines exactly that block.

These need a real provider with visible latency and a live world; the automated suite used a scripted model held open while the test owner turned away.

## Tool calls limited to the offered schemas (TODO 139)

- [ ] With tool routing on (`toolRouting: true`), ask a casual question and let the model drift on a real provider: any action it calls that this chat request did not offer is refused with an explanation and nothing in the world or the queue changes; the companion answers in words instead of claiming it acted.
- [ ] Ask "make me and yourself stone tools" and watch which tool the model reaches for: if it calls `obtain_items` while that group was hidden, the refusal names the group, the next step unlocks it with `request_tools`, and the follow-up call runs.
- [ ] With tool routing off, run the same orders: every tool is offered, so nothing is refused for this reason.

These need a real provider whose calls can drift from the offered schemas; the automated suite used a scripted model.

## Owner-targeted walking across dimensions (TODO 134)

- [ ] Ask "come to me", then step through a portal while the order is still queued behind other work: when it starts, the companion refuses with a reason naming both worlds and stays where it was; nothing is dug or built in the old world.
- [ ] In the same dimension, ask "come here" from a few blocks away: the companion walks over normally.
- [ ] Stand in the nether and type "come here": the reply says it cannot cross dimensions and points at the portal trip, and the companion does not walk toward your coordinates.

These need a live world with both dimensions; the automated suite used a teleported test owner.

## One named speaker (TODO 133)

- [ ] Join as a trusted player, look at a block and say "what is this?"; then disconnect and have the owner look at a different block: the companion does not describe the owner's block as the guest's.
- [ ] As a trusted player standing near the companion, say "remember this spot" and check the place anchor is where you stood; disconnect first and repeat: the companion asks for coordinates instead of saving its own position.
- [ ] With the owner in another dimension, ask about "the block I'm looking at": the refusal names the dimension instead of answering from the companion's feet.

These need two players and a live world; the automated suite used a mock guest and a logged-out player list.

## Proximity conditions (TODO 119)

- [ ] Build a two-room base with a chest of planks in one room, stand in the other, and put a conditional order on `block_within` for the planks: it takes the "not here" branch, and walking into the room makes the next evaluation take the other one.
- [ ] Break the last matching block while a repeat depends on it: the next check flips within a second instead of holding the old answer.
- [ ] Step through a nether portal with the same order queued: nothing is judged from the old world's blocks, and the panel says it cannot tell until the new area is loaded.
- [ ] In a large open area ask for "more than 32 stone within 32 blocks" and watch the tick time in the debug overlay: the first checks answer "cannot tell yet" and the answer appears within a few seconds, with no single-tick stall.

These need a live world with two dimensions; the automated suite used a fixed platform and a teleported companion.

## Progress conditions (TODO 121)

- [ ] Give an order with a `time_elapsed` condition in a world you have played for hours: it waits its own time, not the world's age.
- [ ] Queue two plans with the same `time_elapsed` a minute apart: the second does not borrow the first's clock.
- [ ] Queue a `distance_travelled` order, walk part of the way, let the game save and reload: the companion needs only the distance that is left.
- [ ] Walk through a nether portal with the same order queued: entering the other world is not counted as walking, and the order still needs the blocks you asked for.
- [ ] Pause the plan for a minute: on resume the pause is not counted as travel and the panel shows the remaining distance, not a completed one.

## Container-to-container transfers (TODO 123)

- [ ] Ask for `#minecraft:planks` to be moved between two chests while the companion carries its own oak planks: the birch (or whatever the source held) reaches the target, the carried oak stays in the bag, and the answer names how many were moved.
- [ ] Fill the target down to one free slot, then move a larger count: the call reports a failure naming how many arrived, how many went back to the source and how many are still carried, and both chests account for every item.
- [ ] Restart the game between opening the source and reaching the target: after the reload the withdrawn items — and only those — reach the target, and the source is not taken from twice.

## Acquisition overflow through a real chest (TODO 130)

- [ ] Fill every slot of the companion's bag, lock one nearby chest and leave a second one open, then order something that needs one free slot: the companion walks to the open chest, opens it, stores exactly one unrelated stack and finishes the order; the locked chest keeps everything it had.
- [ ] Give the same order with only a locked chest and an unreachable chest nearby: the companion says its inventory is full and names what it tried instead of putting anything into a container it could not open.
- [ ] Use `find_stored_item` after such an order: the stack the companion made room with is reported in the chest it actually opened.

## Remembered chest capacity (TODO 131)

- [ ] Fill a chest completely with single dirt stacks, then give a plain `store_items` order for cobblestone and watch the companion: it opens the full chest, finds it has no room and walks on to another chest instead of reporting the first one as a place that took the items.
- [ ] Fill a chest with 26 full dirt stacks and leave the last slot with ten dirt, then store five dirt: the five merge into that partial stack and the companion does not open another chest.
- [ ] Put a renamed dirt stack in the last slot of a full chest with plain dirt, then store plain dirt from the bag: the named stack keeps its identity, the plain dirt goes to another chest and the named stack is untouched.
- [ ] After the first case, type `find_stored_item` for the dirt: the remembered slot count of the opened chest matches what you see, not a guess.

The automated suite used freshly recorded and legacy-format observations in a fixed platform; the in-game cases use chests you filled by hand.

## Voice command outcomes (TODO 136)

- [ ] Hold push-to-talk and dictate a command longer than 500 bytes (about 250 Cyrillic characters): the HUD says the command is too long, and nothing of it runs — the line is not shortened into a different order.
- [ ] Send one command and immediately another: both run, in the order you said them; the second may start a second or two later, and the "could not take it that fast" notice does not appear because the client waits out the server's window.
- [ ] Say a command, then start dictating the next one while the first is still being recognized: the first one still runs, even though the newer recording finished first.
- [ ] Queue three commands quickly and start a fourth recording before the queue drains: the fourth is refused with the "queue is full" notice, and nothing is silently lost.
- [ ] While the companion is building, say "stop" as its own command right after another order: both are delivered in that order and the stop ends the work.
- [ ] Change the speech recognition provider or language in the settings while a recording is being recognized: that recording is dropped without running, and the next one works normally.
- [ ] Dismiss the companion with `/friendai dismiss`, then speak: the HUD asks you to summon a companion, and no order is queued.
- [ ] Teleport the companion well out of hearing and speak: the HUD says it is too far away, and the companion does not start work.
- [ ] Speak a normal command: "Sent to your companion" appears with a green dot, and the transcript line stays in your private chat.
- [ ] Stop the server (or leave the world) while a command is being recognized: the HUD says it was not sent instead of showing it as accepted.

The automated client suite drove the same paths with fixture audio on a loopback dedicated server; oversized, rate-limited, dismissed-companion, out-of-order recognition, a settings change and a reconnect ran there, while microphone input, the queue-full notice and the HUD wording need a real device.

## Plan shown before work (TODO 138)

- [ ] With a real provider, ask "Составь план, как построить дом. Пока ничего не делай": the companion lists the steps and says nothing has been started; `queue_show` and the goal board stay empty, and the companion does not move, mine or place anything.
- [ ] Approve it in a separate message ("давай"), and check that the queued plan is the one shown and that it starts once; the approval turn must not plan the order again.
- [ ] Ask for a plan, then change the request before approving: the shown plan is dropped and the new request is handled on its own; approving an old plan is impossible.
- [ ] Ask for a plan with the provider unreachable: the companion says no plan could be drafted and stays put, exactly as a failed planning turn behaves.
- [ ] Say "Составь план и построй дом" in one line: the plan is queued and the work starts, as before.

## Task history detail (TODO 144)

- [ ] Open the companion menu, Tasks tab, with a row whose task stopped (for example after a full inventory): the row shows its plain sentence; clicking or pressing Enter on it opens the rest of the report right below it, with "Blocker", "Reason" and "Next" lines first and a "less" marker at the end.
- [ ] Narrow the game window or raise the GUI scale so the text wraps: the open row stays readable, the collapsed list stays the same height, and a truncated receipt ends with "..." instead of running off the panel.
- [ ] Let a task time out (walk out of reach with a long order): its badge says "Timed out" and the row opens like any other.
- [ ] Switch the language to Russian and English: the labels and the "more"/"less" markers are translated, and the task's own sentence stays in the language the model wrote it in.

The automated suite pins the text split and the layout arithmetic; the click, the wrapping and the keyboard focus need a real window.

## Retry after a partial transfer (TODO 145)

- [ ] Put 5 iron ingots in one chest and ask for a transfer into a second chest you then break (or fill) so the delivery fails: the companion keeps the 5 ingots, waits for the retry, and once the destination is usable again both chests and the companion account for exactly 5 in total, with nothing taken twice.
- [ ] Let a transfer fail its attempts while the destination is gone: after the last attempt the job stops with its own reason instead of withdrawing again on every retry.
- [ ] Save and quit during the retry's wait, then reload: the job comes back with the items it had already withdrawn still carried, and finishes without a second withdrawal.
- [ ] Smelt a batch, break the furnace mid-batch, then restore it: the retry continues the batch it had loaded rather than putting a fresh stack in.
- [ ] After a transfer fails at the destination, retry it from the Tasks tab (not the menu button) once the destination is back: the first batch is delivered, exactly 5 ingots left the source, and the job row reads done. The failed row stays listed in between, so the retry still has a job to name.
- [ ] A step that died by itself (a crash) instead of reporting a failure stays listed and refuses both retries with a line naming the tool; check what it did before asking again.

## Merging queued steps (TODO 146)

- [ ] Queue two brewing steps of two bottles each for the same potion, then ask to optimize the plan: the two steps stay separate; two steps of two and one bottle may become one three-bottle step.
- [ ] Queue three mining steps of the same block, pause the middle one, then optimize: the paused step keeps its place and its pause.
- [ ] Let one step fail between two identical steps, then optimize: the failed step stays where it is and the two around it are not folded over it.

## A fetched prerequisite releases its step (TODO 148)

- [ ] Ask for something that needs an item the companion does not carry, with automatic repair consent (a plan that places planks): the companion fetches it once, then the original step runs in its place, and nothing is fetched a second time.
- [ ] Make the fetch impossible (no source within reach): the plan says it waits for that step and which one failed, and unrelated work still runs.
- [ ] Save and quit while the fetch is queued, then reload: the step still waits for its fetch, and a successful fetch after the reload starts it once.

## A skipped step in a longer order (TODO 149)

- [ ] Queue an order whose first step gathers something unavailable (or right-click Skip on it) followed by a step that needs that same item: the first is reported as left out with its reason, the later step stays queued and says what it is still waiting for, and nothing is started to fake the missing item.
- [ ] Queue the same order with a later step that only had to come after the first: it runs normally, and the finished report lists the skipped step separately from what the other steps did.
- [ ] Skip a step, then read the plan in the queue list and again after a reload: both show the same "omitted" line, and a step that never ran is not listed among the results.

## Automatic fetching for a blocked step (TODO 150)

- [ ] Queue a plan with repair consent whose step needs an item the companion lacks, then pause the plan from the
  companion menu before the fetching starts: no gathering starts, the plan shows as paused, and the step does not
  quietly fetch on the side.
- [ ] Let a trusted player queue a plan that needs an item, then revoke that player's trust while the companion is
  idle: no gathering or container access starts on their behalf, the step stays waiting, and the queue does not blame
  the owner's own orders.
- [ ] Let the companion start fetching for a blocked step, then cancel the blocked step (or its plan): the fetching
  stops at its next tick boundary, nothing is mined or picked up afterwards, and the queue no longer lists it.
- [ ] With a plan paused while the companion is already fetching for it, resume the plan: the same fetching task
  continues instead of being queued a second time, and the blocked step then runs.

## A follow-up that points at the conversation (TODO 151)

- [ ] Say "show me two designs for a small house" and answer with a description of each, then ask for "the second one,
      over there" while looking at the spot: the companion builds the variant you discussed, at the block you are
      looking at, and uses the material you said earlier without asking again.
- [ ] Start a fresh conversation (or clear the transcript) and immediately say "build the second version over there"
      with nothing else in view: the companion asks one short question about which one and where, and nothing is
      queued or built before you answer.
- [ ] Let a trusted player give the same unresolved follow-up: they get the question, not the owner's remembered
      designs, and the reply does not repeat anything from the owner's private facts.
- [ ] Ask the follow-up, then while the reply is still coming, clear the companion menu's transcript history and send
      another line: the queued work follows the newer line, not the cleared one.

## A trusted player's repair under their own instructions (TODO 152)

- [ ] Let a trusted player queue a plan whose first step fails with replans left, and give the owner's profile a
      preferred address and description: the repair completes, the companion never addresses the trusted player with
      the owner's private description, and the repaired step acts as the trusted player.
- [ ] Revoke that player's trust while the companion is waiting for the planner: nothing is queued or repaired for
      them, and the plan stays where the owner can see and decide it.

## Preferences restated in one message (TODO 155)

- [ ] Write "I like redstone. Actually I don't like redstone." in one message: the Memory tab shows the dislike, and
      the next reply treats redstone as disliked.
- [ ] Write "I don't like spiders. Call me Boss.": the Memory tab keeps both facts, and the companion uses the name.
- [ ] Write the same after a reload of the world: the stored preference is still the one you said last.

## Relevance-ranked memory in ordinary and recovery prompts (TODO 156)

- [ ] With lexical retrieval on, save a few unrelated facts, then say something about none of them ("hello there"):
      the assembled request's memory block says nothing is relevant instead of listing old facts.
- [ ] Save "the pickaxe is in the chest by the door", start an order that fails for a missing pickaxe, and read the
      recovery request: the saved fact is part of the memory block, in English and in Russian.
- [ ] Ask about one saved fact in Russian with a Russian message: the fact is selected and rendered; switch retrieval
      off and the ordinary bounded book renders as before.

## Search limits in an acquisition preview (TODO 157)

- [ ] As the owner, ask the companion to show how it would get something that needs a trip: the answer names the
      search scope with its radius and time budget, and a step it has not located yet is marked as such.
- [ ] As a trusted player, ask for the same plan with an expedition: the companion refuses in one line and offers the
      local search instead; the queued work afterwards uses the same scope the preview showed.

## A bounded recipe source list (TODO 158)

- [ ] Add a datapack recipe that reaches a valuable block through a chain more than five recipes deep, then ask
      where the outer item comes from: the answer lists the shallow source it verified and says the list is partial.
- [ ] Start a search for that item and let it fail: the reported result mentions the incomplete source list, and a
      deeper walk after raising the reach finds the deep source.

## Verified receipts stay with their own work (TODO 159)

- [ ] Give the companion an order to fetch and hand you four stone pickaxes, take them, then order the same four
      again: the second planner request does not quote the first delivery as stock, and its plan still arranges the
      pickaxes. Read the request body in the debug log for the "Already verified by earlier tasks" block.
- [ ] Abandon that order halfway, then let the companion repair the same plan: the repair request still cites the
      partial delivery it verified, and a new order for something unrelated cites nothing.
- [ ] Ask a trusted player to do the same: the trusted planner request may cite the receipt; a guest's request never
      does.

## Remembered deposits survive a blocked look (TODO 160)

- [ ] Remember a coal outcrop with two blocks, mine one of them, and build a wall in front of the other. Send the
      companion to that deposit: it reports the trip as failed, keeps the hidden block in `known_resources`, and does
      not tour that spot again when sent right away.
- [ ] Remove the wall (or let the companion mine it) and send it again: the same site is visited and mined normally.
- [ ] Remember a deposit far outside the companion's sight range, send it there once: the visit ends without settling
      anything and `known_resources` still lists the block.

## Edited facts leave retrieval at once (TODO 161)

- [ ] With retrieval enabled and two players talking to the companion (the owner and a guest), ask the owner about a
      remembered fact so both prompts build their search data, then edit that fact in the memory menu. Ask the guest
      something else without mentioning the fact: the reply never quotes the old wording.
- [ ] Delete the fact in the menu and ask the owner about it: the companion says nothing is remembered, not the
      removed line.


## Mining orders plan against tool life (TODO 162)

- [ ] Carry a pickaxe with two uses left and a second pickaxe of the same kind, then ask for a stack of cobblestone:
      the order finishes in one trip and no third pickaxe appears.
- [ ] Carry only the nearly worn pickaxe with no material for a new one and ask for the same stack: the companion
      reports the shortfall and the pickaxe it needs instead of breaking the tool on the first blocks.
- [ ] Carry no pickaxe and point the companion at stone: it refuses to break it (no destroyed drops) and names the
      tool it needs.

## Conversation retention expires without a new message (TODO 163)

- [ ] With a short retention (for example one day) and an existing conversation, skip a day without talking to the
      companion: ask it to read the recent chat and confirm the old exchange is gone.
- [ ] Open the memory panel on that same world before the window passes, leave it open while you advance the save's
      clock past the window, and confirm the old rows disappear from the panel without a reload.
- [ ] Export diagnostics after the window passed and confirm the expired exchange is not in the export, then check
      that the transcript file under `<world>/friendai/transcript/` no longer holds it after the next save.
- [ ] Shorten the retention setting while a world is running, then read the recent chat and open the panel: the
      now-out-of-window lines are gone; the lines inside the new window keep their numbering.

## A forgotten language is learned again at once (TODO 164)

- [ ] Talk to the companion in one language until it answers in that language, then clear the owner's memory in
      the Memory tab (or remove the "Writes in ..." fact) and write one more message in the same language: the
      companion answers in that language again and the language fact is back without a new session.
- [ ] Switch languages for real (three messages in a row in the other language): the companion follows the switch.
- [ ] Set a companion language explicitly in the settings and confirm learned-language changes never override it.

## An edited waiting step survives a reload (TODO 165)

- [ ] Queue a plan with a condition that does not hold yet (for example hauling items the companion does not have),
      use `queue_edit action=update` to change that waiting step's arguments, save and quit, then reload: the
      edited step runs once with the new arguments, the steps before it stay finished, and an unrelated queued job
      is still there.
- [ ] Repeat the edit twice before saving: one job keeps the last arguments.
- [ ] Confirm `queue_edit action=update` is refused with its reason on a step that already finished.

## An interrupted acquisition resumes as the same order (TODO 166)

- [ ] Queue an order whose materials need crafting at a station the companion does not carry, let it start, then
      save and quit while it is crafting (or right after it starts gathering): reload and confirm the order
      continues, the queued delivery steps after it are still there, and the order finishes rather than reporting
      one step as done.
- [ ] Ask for the same item twice, once with `explore` left out and once with `explore: true`, and save/quit the
      world while each is running: after the reload the companion searches exactly as far as it did before,
      whether the option was written out or not.
- [ ] Save and quit while the companion is away on a resource search: after the reload the order is stopped with a
      visible reason instead of starting the search again with a fresh budget.
- [ ] Do the same with a multi-item `obtain_items` order while it is gathering: it resumes from what is already in
      the inventory and keeps the later crafted targets.

## A restored task keeps its remaining time (TODO 167)

- [ ] Start a long order (a big mining or building job) with a short task timeout, let it run most of the timeout,
      save and quit, then reload and resume: the task finishes or reports the timeout after the time it had left,
      not after a fresh full timeout.
- [ ] Do the same while a fight is holding the order frozen: the frozen time and any time the owner is away do not
      count, and the order resumes with the same remaining budget.
- [ ] Change the task timeout setting while the world is closed, reload and resume: the restored task keeps the
      timeout it started under, while the next task uses the new setting.

## A delayed plan repair notices a reordered or reassigned step (TODO 168)

- [ ] With a slow provider, ask for a repair of a blocked plan, then before the reply arrives reorder its queued
      steps (or raise one step's priority): the reply is refused with "the plan changed" and the companion plans
      again instead of applying the old repair.
- [ ] Repeat while an authorised edit moves one pending step to another requester with the same arguments: the old
      repair is refused, and a fresh one runs as the step's current requester.
- [ ] Reorder a completely different plan while a repair is being prepared: the repair still applies.

## A pause menu is named as the gap's cause (TODO 192)

- [ ] In singleplayer, start an order, then open the pause menu and keep it open for several seconds before
      resuming: the next `clock.gap` in the world log says `reason=paused` with a `pausedMs` close to the gap,
      not `unknown`.
- [ ] Open and close the menu twice in a row: the second gap is still attributed to the pause rather than to a
      slow tick, and a companion that was not paused logs `slow-tick` or `unknown` exactly as before.

## A planner proposal is measured against the owner's real order (TODO 204)

- [ ] Ask for "bring me 4 cobblestone and then chop a tree", wait for the automatic planner, and watch the log: a
      proposal that would only chop the tree is refused with "does not cover the order" and nothing is queued;
      the next proposal, which digs the stone and hands over four, starts.
- [ ] Queue the same order by hand with `queue_add` and only a `give_items` for two: the call is refused and names
      the four the owner asked for, while the full delivery is accepted.

## A plan is judged per branch (TODO 205)

- [ ] Ask for "bring me 2 bread". When the planner proposes a conditional that gives one bread on each arm, the
      proposal is refused and names the two the owner asked for; the next proposal, which gives both in one step,
      starts.
- [ ] Ask for "give me 2 bread and keep 1" with two separate hand-overs that each say `retain: 1`: the plan is
      refused for the kept share, while one hand-over that keeps one is admitted.

## A build is proved where it was built (TODO 206)

- [ ] Ask for "build a house". When the planner proposes a plan that never calls `build_structure`, the proposal is
      refused and names the build; the corrected proposal, which builds it, is queued.
- [ ] Let the companion build, then ask it to re-check its own goal with a criterion that points at an old wall a few
      blocks away: `finish_goal` refuses with "checks the build site", and the goal stays open until a criterion
      checks the block where the house actually stands.

## Stopping a request really stops it (TODO 207)

- [ ] With a slow or unreachable provider configured, ask the companion something and press stop while the request
      is still running: the server log shows one attempt and no retry after the stop, and the next message gets an
      ordinary answer.
- [ ] Watch a request that the provider keeps failing with a retryable error: it ends within one request timeout in
      total, not one timeout per retry, and the failure line names the provider's error.

## A daily routine runs every day, once (TODO 208)

- [ ] Set a morning routine in the first in-game day: `list_routines` shows it due that same day, not the next, and
      it runs when morning arrives.
- [ ] Let a morning routine finish and read `list_routines`: the next due day is tomorrow, not the day after; the
      following morning runs it once.

## A routine survives a crash mid-occurrence (TODO 209)

- [ ] Set a morning routine, let the morning arrive, and close the game while its plan is still running: start the
      game again and wait; `list_routines` shows the occurrence's real result (done or failed), the run counts once,
      and tomorrow's morning is still due rather than the day after.
- [ ] Do the same for a routine that finished while the game was closing (its plan is in the history, not the queue):
      the result is recorded once and the run cap is charged for that occurrence, not for an extra one.

## Free time quiet after a settings change (TODO 210)

- [ ] Start free time, switch autonomy off in the settings while the companion is choosing its activity, then save:
      it says nothing, starts no work, and the activity list in the companion menu shows the shift ended with the
      reason instead of staying open.
- [ ] Turn offline work off, start free time, and logout while the companion is choosing: nothing is queued or run
      while you are away, and the shift is closed when you look again.
