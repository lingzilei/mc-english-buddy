# Changelog

All notable, player-visible changes to Friendai. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/); the version in each heading is the `mod_version` in `gradle.properties`.

The file starts at 0.87.0. Earlier versions predate it, so their history stays in `git log`. Every shipped change adds a line here; see `AGENTS.md`, "Changelog", for the categories and the wording.

## [Unreleased]

### Added

- Reach your companion across distances and dimensions by default. Direct spoken replies retain directional sound nearby and play centred at full volume farther away.
- Configure subtitle timings, directional speech range, minimum directional volume and survival hunger.
- The companion's subtitles start with its name in gold, so they are easy to tell apart from your own dimmer Live line. The name tag switch and the three subtitle colours are in the advanced Voice settings.

- Show subtitles for synthesized companion speech. One setting controls synthesized and Live subtitles and is on by default.
- In Live voice, see what you just said in a dimmer line above the companion’s reply.
- In Live voice, the game reads the bridge's "are you still there?" reminder aloud and, once the microphone is released, the reason Live closed.
- In Live voice, the game tells the bridge when a reminder or closing notice actually starts and stops playing, so the bridge can tell the companion's voice from the player's on open speakers.
- Model requests and supported cloud speech report available usage counters in the existing logs. An offline report estimates cost and prompt cache savings.
- Live voice can use a short summary of the player's current surroundings and recent in-game chat when answering.
- Companion speech can switch between 19 speaking styles within a sentence in OpenAI Realtime. Each change starts a new clip, with very short fragments joined to a neighboring clip. The mood mark follows the clip currently playing. Ordinary replies default to a friendly tone, and listeners can switch speech emotions off in Voice settings.
- Companions can start a short, private conversation about the game or a known interest. The server has quiet, normal and chatty pacing presets.
- Live voice hands game orders, detailed questions and remembered facts to the same companion as push-to-talk. Each delegated reply appears in game chat and is spoken by Live voice.
- Servers can assign a separate model profile to informational events and proactive conversation.
- The companion can act as a guide: while you are near and nothing is dangerous, it looks at your backpack and the beginner steps you reached and may suggest one next step in a short line. It is on by default and has its own interval and hourly limit.
- The companion sees what is in your backpack and which beginner steps you have reached when you talk to it.
- The companion remembers your home when your bed sets your respawn point, and each village you walk into, and tells you once. Both are on by default.

### Changed

- An unfinished goal with nothing left to try no longer makes the companion say a fixed "I'm stuck" line; it stays quiet unless it has something to say.
- Questions can look up a recipe without asking for more tools, and orders in an unrecognized language can travel to a saved place.
- "Remember this is home" and "remember here" reach a turn that can save the place.
- Usage records show the guide's requests under their own route.
- Exact English and Chinese movement orders, routine progress and repeated goal checks use local handling. Automatic recovery stops when it reaches its configured failure limit.

### Fixed

- During English practice, the companion mostly speaks English, gives brief Chinese hints when helpful, and skips sentence-by-sentence translations.
- Live voice no longer closes when you open your inventory, a crafting table, a furnace or a bed, see the death screen, pause the game or switch to another window. It ends when you double-tap the Share key or hold it to talk, leave the world, or stay quiet until it times out. An order you speak with a screen open still reaches the game; in the pause menu it runs once you resume.
- Let polite Chinese requests with question marks start work, and show a short companion reply when a model request fails.
- Respawn near the living owner when there is safe ground in their current dimension, and point controller players to Summon in the pause menu. When hostiles stay close until the deadline, respawn a few blocks from the owner and follow them instead of returning at a distant bed; while the respawn is pending, say the companion will be right back instead of asking for a summon.
- Direct replies near the edge of the directional range fade smoothly into centred full volume instead of jumping. Chinese ability questions such as “你会钓鱼吗？” stay conversation, while “你能来我这里吗？” and “我们去砍树吧？” start work. Oversized requests and cut-off speech get a short companion line instead of technical details; provider settings show the provider's rejection text again. The instruction skill budget can reach 10,000 characters.
- Show only the network condition in Live weak-network captions.
- Turning off "Remember important places automatically" also keeps the automatic home and villages out of the place book, including for settings saved before those existed.
- Using the same bed again no longer moves a home you placed yourself, and the companion tells you about a remembered home or village in one short line, wherever you are, without starting any work.
- "带我回家好吗？", "我们回家吧" and other Chinese trip requests can travel to a saved place, while Chinese questions without a question mark, remarks and requests for help with English stay conversation.
- Recipe questions use the dialogue profile when configured. Otherwise they can look up the recipe without starting work.
- Importing settings keeps the guide's switch and profile, renaming a model profile updates the guide's reference, and a missing guide profile name is kept for when it is set up.
- When the Live bridge stops answering, the game frees its audio without reading the closing notice, and a Live reminder still waiting to play is dropped when Live ends.
- The Live closing notice, including the one after the voice page is closed or lost, is read aloud even when the game's own keep-alive is the first to find that Live has closed.
- A renamed companion called by name while it is coming back says so.
- Respawn searches and automatic village discovery use already loaded chunks. When the place book is full, village registration can be retried after a place is freed.
- The guide does not ask the model again while your progress is unchanged since it last chose to stay quiet, and keeps quiet once free time has started.

- Recognize Chinese question marks, keep direct orders on the action route and answer a silent player turn that started no work.
- Use the companion's configured language for short movement and accepted-work replies.
- Ask the player to repeat when cloud recognition returns no words.
- Live voice and local recording wait for exclusive access to the microphone, including during settings previews. A late Live status leaves the newest local recording indicator visible.
- Waiting deliveries let their gathering work start. Replacing a delivery removes its obsolete gathering dependency, and pausing or cancelling its plan also pauses or cancels its trip to recover death drops.
- A tool exchange finishes with the provider that started it when the active profile changes. Test connection applies the same profile validation as ordinary requests.
- Streamed speech drops evicted sentences before requesting synthesis, skips unfinished Chinese hints, and shows one retry hint during a brief connection outage. Nearby private replies use the configured playback option.
- Plan waits and blockers are explained in the companion's own words, with one gentle follow-up when a decision is still needed.
- Exact voice orders are acknowledged in the companion's language even when the game interface uses another language.
- Casual phrases like “wait a second” reach the model while work is active. An idle or following companion still waits in place on hearing them.
- Alternate and unclosed speech emotion tags stay out of chat and narration, and the words following an unclosed tag can still be spoken. Closing tags end the current style span.
- Hunger notices address the companion so it does not mistake its own hunger for the player’s.
- Companions pause before respawning, avoid hostiles near their landing spot, and fall back to their bed or world spawn when the wait runs out. The knockout notice shows the summon command when manual return is required.
- Proactive conversation and local fallback topics follow the companion's configured language, or the owner's learned language in automatic mode.
- Deliveries use carried stock. After a death, the companion can recover its own drops and wait for matching gathering work before a delivery.
- The Live microphone indicator stays visible until release, and local wake listening waits for the same release.
- Anthropic thinking uses the validated output cap and records usage when thinking exhausts it.
- OpenAI Responses keeps reasoning across a tool continuation.
- Speech prefetch skips sentences evicted by the same burst.
- Live voice releases the local microphone and narration after a sustained bridge disconnect.
- Chinese requests and common English requests for help reach the profile that can act in the world.
- Queued deliveries with a short supply hand over what is available. Automatic delivery recovery requires loss recorded during a death in the current server session.
- Anthropic tool calls work with reasoning configured. The dialogue profile uses the shared request deadline.
- Cloud speech distinguishes authentication, quota and network failures.
- Owners can hear private replies beyond nearby range or when the companion is outside their view.
- The next utterance can synthesize during playback. Stopping speech also cancels the prefetched utterance.
- Narration keeps ordinary Chinese text and skips bracketed Chinese hints when English practice hints are enabled.

## [0.238.0-family.1] - 2026-12-03

### Added

- Companion owners can extend their own hearing range up to 256 blocks. Guest hearing and nearby speech still use a maximum of 64 blocks.
- English practice can show one short Chinese hint in chat while keeping narration in English.
- OpenAI recognition can use English and Chinese language hints plus Minecraft vocabulary. OpenAI Realtime synthesis adds the Cedar voice by default and plays only finished audio clips.

### Fixed

- After losing delivery stock, the companion picks up nearby items first and can gather the rest of your full request, including any reserve it needs to keep.
- The Mac play setup retains its dialogue profile, live voice shortcut, local danger warnings and spoken order acknowledgements when updating from the local 0.221.10 build.

## [0.237.24-family.1] - 2026-12-03

### Fixed

- When your companion loses the items it was going to bring you, a queued delivery that allows automatic repair can gather the missing stock before trying to hand it over.
- A large companion map now saves and opens again with its observed terrain and routes intact.

## [0.237.24] - 2026-12-03

### Fixed

- An exact stop order from the owner in chat or voice now ends free time, stops the current task and cancels the pending reply, just like Stop in the menu or `/friendai stop`.
- Stopping your companion now also stops an unfinished planning request and its pending retries. If planning times out, it cancels that request before trying again.
- After exploring a large area, your companion's saved map now keeps all its recorded terrain across a world reload.
- When the only visible trees have already been tried or cannot be felled safely, your companion stops searching and tries to gather reachable logs instead.
- Work your companion had already accepted no longer disappears when you reload after lowering the queue limit in the settings, and a plan that is waiting on several finished plans keeps those results across a reload instead of the whole queue being dropped.
- If somebody else takes over, replaces or locks the furnace or campfire your companion is cooking at, it now stops and says so instead of collecting whatever is in there: it no longer reports another player's items as the result of your order, and it never takes the fuel back from a station it may no longer use.
- Making charcoal no longer loses the logs it is about to cook: the companion used to take one log from the bag as fuel for the same batch, so the furnace could show a log in the input slot and its fuel at once. Firewood the batch does not need can still be burned, and an item the furnace or campfire accepts afterwards is never counted twice.

## [0.237.20] - 2026-11-30

### Changed

- Several companions planning how to fetch an item on the same server tick now share one planning allowance instead of each spending a full one, so a crowded server stays responsive while they work things out; a companion on its own plans exactly as before.

### Fixed

- When your companion set two jobs aside because you had paused them, or because something urgent interrupted them, then did something else and only then reloaded the world, each of those jobs now comes back with the progress and time it had already spent instead of one of them being forgotten; both finish once, in order.
- A plan that waits for an earlier goal to be met no longer stays stuck forever after the companion has finished a few other goals: the settled goal a waiting plan still names is kept until that plan no longer needs it, instead of being forgotten as old history.
- A plan you or your companion queued but that has not started yet can now be repaired by the planner with the same kind of step that queued it, instead of only with unrelated general steps; a build held before its first block is placed is still repaired as a build.
- A free-time shift that ends while the companion is still drafting its plan — because its time ran out, you came back, or you paused it — now drops that draft instead of keeping the planner busy with it, so the next stretch of free time starts without waiting for a reply that can no longer be used.
- A companion no longer walks off to a remembered spot or goes exploring for the first ingredient a recipe names when another ingredient it accepts is growing right where the companion stands; it now weighs up to six interchangeable ingredients before deciding where to go.
- Making room in its own bag no longer spends the ingredients a companion still has to gather for an order it is working on; while none of a recipe's ingredients can be fetched yet, the order keeps reserving the one it would ask for.
- Two companions sharing a base no longer block each other's work because both call their own home "home", and two companions that give one worksite different names no longer work it twice.
- Asking your companion to do something of its own ("go chop some wood") while the planner is off no longer sends it off on unrelated work such as cooking because it happened to be hungry; it either does exactly what you asked, or says in one line that it could not plan it.
- A companion's free time no longer places, builds or clears anything while "Allow building" is off in the settings, including a plan it already queued or one restored after a reload; the same steps asked for by you still run.
- Free time a companion started on its own no longer stops on its first step with an unexplained failure when that step is an ordinary wait, rest or move the companion chose from a template rather than from a drafted plan, and a plan like that now survives a reload.
- A companion no longer counts a meal it ate, a gift it received or any other unrelated item in its bag as proof that a gathering step worked, so it stops repeating a route that is actually blocked; a genuinely new source of the same block still counts even when it replaces one.
- A finished building is now checked once more before the companion calls it done: a block a player, a flow of water or a falling block removed while the last walls went up is put back instead of being reported as a finished build, and a cell that keeps coming back is named in the answer rather than counted as a success.
- Starting, failing or finishing a building no longer makes the game pause while the companion writes down where it had got to; a slow or busy disk is handled in the background, and the notes survive a reload exactly as before.

## [0.237.7] - 2026-11-30

### Fixed

- A long plan the companion corrected after it failed is now sent again instead of being refused as a repeat of the failed one.

## [0.237.6] - 2026-11-30

### Changed

- Several companions searching for a route on the same server tick now share one time allowance instead of each taking a full one, so a busy server no longer freezes when many of them are trying to find their way at once. A lone companion searches exactly as before, and the new "Shared path search per server tick" setting bounds the total.

## [0.237.5] - 2026-11-30

### Fixed

- A spoken reply the companion had to reword for you — because it held a raw identifier or a coordinate — is now still read aloud, instead of being shown in chat and left silent.

## [0.237.4] - 2026-11-30

### Fixed

- After a tool the companion asked for fails, the answer it had prepared but not yet spoken no longer comes back later as something it already told you.

## [0.237.3] - 2026-11-30

### Fixed

- A free-time activity whose very first step cannot start now ends with that concrete failure instead of sending you a report that its plan has disappeared.

## [0.237.2] - 2026-11-30

### Fixed

- A companion reloaded while it was gathering something for a paused step no longer keeps that gathering paused forever after you release the step, and a reload after you cancelled the step drops its gathering instead of starting it for nobody.

## [0.237.1] - 2026-11-30

### Fixed

- A companion whose queue is already full no longer stops the server tick when it tries to gather a missing item for a waiting step: it leaves the step waiting, and the gathering starts by itself once the queue has room.

## [0.237.0] - 2026-11-30

### Fixed

- A line you spoke privately can no longer shape an answer spoken out loud to everyone: the companion now keeps private and public conversations apart, and the conversation it restores after a reload or re-summon contains only the lines of the same kind as the answer it is about to give.

## [0.236.9] - 2026-11-30

### Fixed

- A companion repairing a plan it had already started is now asked for the flat steps that repair accepts, so a repair no longer fails because the plan came back in a shape only a new plan can use.

## [0.236.8] - 2026-11-30

### Fixed

- A free-time activity no longer repeats work the companion is already doing when that work sits inside a plan's condition or repeat, such as walking to a place chosen by a branch.

## [0.236.7] - 2026-11-30

### Fixed

- A free-time activity whose plan arrives after autonomy was switched off, or after you left with offline work disabled, no longer starts: the companion drops the plan, ends the activity with the reason and stays where it is.

## [0.236.6] - 2026-11-30

### Fixed

- A routine that was running when the game closed now picks up the plan it had queued instead of reporting it as interrupted, records its real result once, and keeps tomorrow's occurrence due.

## [0.236.5] - 2026-11-30

### Fixed

- A daily routine no longer skips a day after it finishes, and a routine created during the world's first day now runs that day instead of waiting for the next one.

## [0.236.4] - 2026-11-30

### Fixed

- Stopping the companion now really stops its model request: the request no longer keeps running in the background, no retry or fallback request is sent after the stop, and one time limit covers the whole request instead of each attempt getting a fresh one.

## [0.236.3] - 2026-11-30

### Fixed

- A house you asked the companion to build is now proved where it was actually built: a plan that places no structure is refused, and a wall that already stood somewhere else can no longer mark the build as done.

## [0.236.2] - 2026-11-30

### Fixed

- A plan is now judged by what each of its branches actually delivers: two alternative steps that each hand over one item no longer pass for an order of two, and two hand-overs that each promise to keep some items no longer add their promises together.

## [0.236.1] - 2026-11-30

### Fixed

- A companion whose free-time shift starts a reflex no longer crashes the server: the shift's own plan queue recursed into itself until the stack ran out.

## [0.236.0] - 2026-11-30

### Added

- Automatic planning and `queue_add` now apply one rule: a plan that leaves out an item or quantity you asked for is refused before the companion starts it, instead of a job starting that could never deliver the whole order.

## [0.235.13] - 2026-11-30

### Fixed

- Asking the companion to retry a failed item transfer or furnace batch now finishes the batch it had already taken instead of taking a second one; a step that may already have changed the world without recording what it did stays in the queue and is refused with an explanation until you check it.

## [0.235.12] - 2026-11-29

### Fixed

- A malformed tool call from a provider (arguments sent as text instead of an object) is now refused as an error instead of being run with empty arguments, so a garbled "stop" can no longer cancel the companion's running work.

## [0.235.11] - 2026-11-29

### Fixed

- A provider reply whose tool call has no name no longer freezes the companion: the call is refused with an explanation, the valid calls of the same reply still run, and the next message is answered normally.

## [0.235.10] - 2026-11-29

### Fixed

- The companion's log now gives each routine record its real cause: a follow that makes way for work says why, a free-time shift is recorded before its plan starts, a "no food here" failure lists what it searched, and the companion's own errands are no longer logged as commands.

## [0.235.9] - 2026-11-25

### Fixed

- The companion's log now says when a finished step had nothing to check and names the goal criteria a plan was judged against, instead of reporting both as an unknown outcome.

## [0.235.8] - 2026-11-25

### Fixed

- The companion's log now records every line it says, including the acknowledgement after a queued plan and the note when a turn reaches its step limit, and names why a generated reply was not said.

## [0.235.7] - 2026-11-25

### Fixed

- The companion can now fell a tree that stands on higher ground than it does, instead of giving up because the climb side it chose was buried in the slope.

## [0.235.6] - 2026-11-25

### Fixed

- A routine note about the companion cancelling its own plan is logged as info instead of a warning; guest, authority and backlog refusals still warn.

## [0.235.5] - 2026-11-25

### Fixed

- The companion's log now says which limit a rejected plan broke, and by how much, instead of recording every too-large plan as the same failure.

## [0.235.4] - 2026-11-25

### Fixed

- A stall in the companion log now names a pause menu (`paused`) instead of `unknown`; a slow tick, a wall-clock jump and a genuine freeze keep their own reasons.

## [0.235.3] - 2026-11-25

### Fixed

- When the companion cannot change a queued step, the refusal now names what does work — retry the step, patch a plan that has not started, or cancel the rest — instead of only saying the step is already finished.

## [0.235.2] - 2026-11-25

### Fixed

- A turn that uses up its steps before finishing now tells you so instead of going quiet, and every turn records exactly one outcome in the companion log.

## [0.235.1] - 2026-11-25

### Fixed

- A goal is no longer stuck on the plan that failed it: once a plan ends, the companion can give the same goal a new plan, and the goal keeps its criteria and its remaining replan attempts.

## [0.235.0] - 2026-11-25

### Changed

- A greeting, a question or a task update now carries only the tools the companion can use instead of its whole catalogue, so those replies start faster and cost fewer tokens; when an order needs a family of tools that was not loaded, the companion asks for it in one step and the refusal names it.
- The queue and goal controls arrive when the companion is about to start work rather than riding on every message, and a failed plan still gets the whole repair kit.
- A chat reply now carries a shorter instruction set: the queue, plan and handover rules only appear on the turns that can act on them, while the companion's voice, its facts and its honesty rules stay the same.
- The instructions that repeat from turn to turn are now sent as a cacheable prefix, so providers that support prompt caching charge the full price for them once per conversation instead of on every message; the companion log's usage line now also reports the tokens served from and written to that cache.
- A very long tool answer, such as a full queue or inventory listing, is shortened before it is re-sent with the next step of the same reply: the companion keeps the beginning and the end, sees how much was left out, and asks again for the rest when it needs it.

## [0.234.2] - 2026-11-25

### Changed

- A long order no longer searches the same evidence twice: when nothing around the companion has changed since its last planning step, the earlier plan is reused, and a batch hands its chosen plan to the gathering it starts. The task's log line now also reports what each planning pass cost, so a slow pass can be told from a stalled one.

## [0.234.1] - 2026-11-25

### Fixed

- A stall in the companion log now says whether an expensive task tick or a paused game caused it: the record names `slow-tick` only when the measured work covers the pause and otherwise reports `unknown` with the times it did measure.

## [0.234.0] - 2026-11-25

### Changed

- The companion log now says what a long order is actually doing — the tree attempts that gave nothing, the switch to mining the reachable logs, the items collected so far and what refuses the route — instead of repeating "progress"; a stuck order can now be stopped for making no verified progress at all.

## [0.233.23] - 2026-11-25

### Fixed

- A task's progress line now appears once in the companion log instead of twice, while the owner log file keeps its single record.

## [0.233.22] - 2026-11-25

### Fixed

- An order that keeps being blocked the same way now stops and says what refuses it instead of alternating between equivalent sources until its step budget runs out; one blocked route on its own still lets another source supply the item.

## [0.233.21] - 2026-11-25

### Fixed

- A wood order whose nearby trees cannot be felled now switches to mining the logs it can reach after two such trees instead of walking to as many as eight; the log also says why each attempt gave nothing.

## [0.233.20] - 2026-11-25

### Fixed

- An acquisition step counts as done only when it actually changed something: a block whose drops never reach the bag no longer gets counted as progress, and the companion tries another source instead of walking the same unchanged route until it runs out of time.

## [0.233.19] - 2026-11-25

### Fixed

- An acquisition stopped by its time limit now still finishes what its running step had proven: a trip that found a remembered deposit gone forgets it instead of walking back to the same empty spot next time.

## [0.233.18] - 2026-11-24

### Fixed

- A mining search now finds an ore through whichever variant it meets underground, such as deepslate iron ore, instead of digging past it while looking for the other variant.

## [0.233.17] - 2026-11-24

### Fixed

- A wool order now shears the sheep that can supply it: a request for white wool skips a nearer black or already shorn sheep, and the companion makes or asks for shears instead of walking to the flock empty-handed.

## [0.233.16] - 2026-11-24

### Fixed

- An order for a few carrots no longer strips the whole field: the companion harvests only the crop it was asked for and only as many as it needs, leaving other crops, empty soil and tilling alone.

## [0.233.15] - 2026-11-24

### Fixed

- A new search order no longer continues the previous trip's budget or its walk home: a search started from a different place, or for a different set of blocks, begins on its own, while an interrupted trip from the same place still keeps what it already spent.

## [0.233.14] - 2026-11-24

### Fixed

- The companion no longer walks off on a search leg its remaining time or range cannot pay for and then turns around halfway: a destination the search refuses is not dispatched, so the trip either picks a nearer spot or heads home and says why.

## [0.233.13] - 2026-11-24

### Fixed

- A baking order that needs several cakes now reuses the same buckets: the companion refills the buckets the previous cake handed back instead of collecting a separate set for every cake, and the buckets end up in its bag when the order is done.

## [0.233.12] - 2026-11-24

### Fixed

- A goal you rename in the companion panel now survives a restart even if nothing else happens before you quit; an edit that is refused because the goal changed or the text was empty is reported and leaves the stored goal as it was.

## [0.233.11] - 2026-11-24

### Fixed

- A plan the companion is still drafting for an active goal no longer queues work you already finished: when you gather part or all of what the goal asked for before the draft arrives, the companion rechecks the goal and either carries on with a fresh plan or reports that nothing is left to do, instead of repeating the work.

## [0.233.10] - 2026-11-24

### Fixed

- A cooking order no longer spends its ingredients on the wrong dish when the selected furnace, smoker or campfire would turn them into something other than what was asked for: the companion leaves the ingredients in the bag and reports what that station would have made instead.

## [0.233.9] - 2026-11-24

### Fixed

- The companion now brings enough fuel for a cooking order, counting what each fuel actually burns instead of one item per eight: a batch is no longer started with a quarter of the fuel it needs, a campfire cooks without carried fuel, and a fuel added by a data pack is used when it is at hand.

## [0.233.8] - 2026-11-24

### Fixed

- When hunger interrupts an order, the companion no longer eats the raw food or wheat that order still needs: it finds another meal while one exists, and when none does it feeds itself and says that it used stock set aside for the queued work.

## [0.233.7] - 2026-11-24

### Fixed

- A queued plan edited after a reload, or by someone other than whoever queued it, still runs every action the edit leaves in it instead of stopping the whole plan at its first step.

## [0.233.6] - 2026-11-24

### Fixed

- A repair the companion was still preparing no longer applies after you reorder or reprioritise the queued work, or after an edit changes who has to do it: the stale repair is dropped and the companion plans again against what is queued now.

## [0.233.5] - 2026-11-24

### Fixed

- A long task interrupted by a save no longer gets a fresh time limit after the world loads: it resumes with the working time it had left, so a task that was nearly out of time finishes or reports the timeout instead of running on for another full period.
- Suspended or offline time still does not count against that budget, and the saved task keeps the limit it started under even if the server's timeout setting changed while the world was closed.

## [0.233.4] - 2026-11-24

### Fixed

- An acquisition interrupted by a restart continues as the same order: gathering or crafting at a station picks up from what the companion now carries and keeps the steps queued after it, instead of reporting one finished step as a finished order.
- Leaving out the `explore` option and writing `explore: true` now behave the same after a load, so the companion searches exactly as far as you asked.
- A resource search that was running when the world was saved is stopped with the reason instead of being restarted with a fresh budget, and a batch order that was gathering its material is rebuilt the same way as a single-item order.

## [0.233.3] - 2026-11-24

### Fixed

- Changing the arguments of a step a plan is waiting on no longer risks the whole queue after a reload: the edited step and the plan's own saved progress now stay in step, so the edit runs once, the plan's finished steps stay finished and unrelated queued work comes back.
- A world saved by an older version with that inconsistency now loads instead of losing its queue, and if one plan's saved step cannot be matched to its job at all, only that plan is stopped with a visible reason while the rest of the queue keeps working.

## [0.233.2] - 2026-11-24

### Fixed

- Forgetting the companion's learned language in the memory menu now really forgets it: the next message you write in that language is learned again immediately instead of being ignored for the rest of the session.
- A language changed outside the conversation, such as by clearing the companion's memory or editing the saved record, is honoured from your next message on, and a real language switch still needs three messages in a row.

## [0.233.1] - 2026-11-24

### Fixed

- Conversation lines older than the configured retention period now disappear everywhere at once: from the companion's `recent_chat` answers, from an open memory panel and from a new diagnostic export, and the next save rewrites the transcript file without them, even when nobody has spoken since the window passed.
- A transcript loaded after a long break, or after you shortened the retention setting, no longer shows exchanges that already expired; the lines that remain keep their numbering.

## [0.233.0] - 2026-11-24

### Added

- Mining orders now plan against the remaining durability of the tools the companion carries: a nearly worn pickaxe with a compatible spare completes the whole order, and without a spare the companion prepares a replacement before setting out instead of stopping after a few blocks.
- A mining trip for a material keeps a little tool life in reserve for the walk there, and a block whose drop needs a tool the companion does not carry is no longer broken at all.

## [0.232.7] - 2026-11-24

### Fixed

- When you edit or delete a remembered fact, the companion's search data for it is dropped at that moment instead of lingering until each speaker's next message, so one player's views never keep words from a fact that no longer exists while another speaker asks something.
- A fact cleared in bulk, or replaced while the companion was still preparing a search, is never listed back from memory.

## [0.232.6] - 2026-11-24

### Fixed

- A visit to a remembered deposit no longer erases it when the companion cannot see it: only a block a fresh, complete look proved gone or replaced is forgotten, while a block hidden behind a wall, in an unloaded chunk or still being checked stays known.
- A spot the companion already failed to see the deposit from is not checked again right away, and opening the sightline lets the same place be used again.

## [0.232.5] - 2026-11-24

### Fixed

- When the companion plans follow-up work, it now only counts what the same goal or the same job actually proved, so a delivery made for one request no longer reads as stock another request can rely on.
- A count of items the companion was merely carrying is checked against what it really has now: gone items are not quoted, and a partly used stack is reported with what remains.
- A trusted helper's plan may cite that work, while a guest's never does.

## [0.232.4] - 2026-11-24

### Fixed

- Asking where a resource comes from now says when its recipe chain was too deep to finish: the answer keeps the sources it did verify and warns that others may exist, instead of reading as if nothing else could provide it.
- A resource search that ends without a find now mentions that its source list was incomplete, so "can't get it here" no longer stands in for "I stopped looking".

## [0.232.3] - 2026-11-24

### Fixed

- Asking the companion to show how it would get something now names the search it may run and refuses an expedition the asker is not allowed to order, so a plan shown to a trusted player no longer promises a trip the companion would never make.
- A preview now marks a search it could not verify yet instead of presenting it as an ordinary step.
- When the companion works out whether something can be made where it stands, it no longer counts a tool or a workbench that would itself need a search trip.

## [0.232.2] - 2026-11-24

### Fixed

- A message that has nothing to do with anything the companion remembers no longer drags old facts into its memory block, so it stops answering from memories the current line never touched.
- When a job fails, the companion now looks for the goal and the problem in what it remembers, so a saved note like where the pickaxe is kept can actually be recalled for the order that needs it.

## [0.232.1] - 2026-11-24

### Fixed

- When one message both corrects and restates how you want to be called, or what you like, the companion now keeps what you said last instead of whichever phrase its reader happened to check first.
- A short refusal such as "I don't." no longer hides the name you give in the very next sentence.

## [0.232.0] - 2026-11-24

### Changed

- A batch that needs a material several recipes accept, such as the stone for a tool set, now gathers it from the best sources it can reach and spreads the amount across several sources when one cannot cover it. Stone in a chest nearby is used before a trip that would have to search for more, and a source that holds only part of the amount is no longer skipped.

## [0.231.2] - 2026-11-24

### Fixed

- Getting an item out of a very large recipe book no longer ends with "can't get … here" when the search simply ran out of planning work. The companion now says it stopped at its planning limit, reports what it spent, and keeps looking at other ways to make the item instead of writing it off as unavailable.

## [0.231.1] - 2026-11-24

### Fixed

- A trusted player's failed plan is now repaired under that player's own instructions: the planner no longer receives the owner's private address or companion description, and the repaired steps still run as the player who asked for them.
- If a player's trust is withdrawn while the planner is still answering, the repair is dropped instead of being queued for someone who may no longer run it.

## [0.231.0] - 2026-11-24

### Added

- A follow-up like "build the second one over there" now reaches the planner with the conversation you had and what the companion remembers, plus the block you were looking at, so it builds the variant you discussed in the place you meant instead of guessing.
- When nothing in the conversation, the companion's memory or what you are looking at settles what a follow-up refers to, the companion asks you one short question and queues nothing, rather than starting work on a target it invented.


## [0.230.5] - 2026-11-24

### Fixed

- A paused order no longer makes the companion fetch things on the side: while the plan or the step is held, no
  gathering is started for it, and fetching already under way pauses with it and resumes from the same place.
- A player whose trust was withdrawn no longer gets gathering or container access started for their order; the step
  simply waits, and an order the owner can still run is served normally.
- Cancelling a step now also stops the fetching started for it instead of letting it finish in the background.

## [0.230.4] - 2026-11-24

### Fixed

- An order whose optional step could not be done now carries on with the rest instead of stopping to ask: a step you
  skip, one whose condition turned out not to apply, and one that failed because the order allowed it are each
  reported as left out, with the reason, next to what the other steps actually did. A later step that needs the thing
  the left-out step was supposed to produce still waits and says what it is waiting for.

## [0.230.3] - 2026-11-24

### Fixed

- A plan that pauses because the companion has to fetch something first now carries on by itself once that is fetched:
  the original step starts, in its original place, without asking for the same thing twice. If fetching fails, the plan
  says which step it is waiting for instead of forgetting why it stopped.

## [0.230.2] - 2026-11-24

### Fixed

- Merging queued steps no longer folds work that has to stay separate: a step waiting between two others keeps its
  own turn, two orders from different owners are never combined, and brewing steps merge only up to the three bottles
  a stand operation can take, so a merged order is never rejected when it starts.

## [0.230.1] - 2026-11-24

### Fixed

- A transfer or a furnace batch that fails partway no longer takes its items twice: its retry continues from what the
  failed attempt already withdrew or loaded. An attempt that crashed before it could record anything waits for your
  decision instead of repeating an action that may already have changed the world, and the same progress survives a
  reload.

## [0.230.0] - 2026-11-24

### Added

- The Tasks tab now opens a long history row in place: a stopped task leads with the blocker and the next step it
  would take, followed by the rest of its report, so you can see why the bread never arrived without reading the
  whole sentence. A task that ran out of time has its own "Timed out" label instead of a plain failure.

## [0.229.0] - 2026-11-24

### Added

- You can ask to see a plan before any work starts ("make a plan for a house, do nothing yet"): the companion shows
  the steps it would take, starts nothing, and waits. Say go ahead and that plan is queued as it was shown; say
  anything else and it is dropped. A plan shown this way cannot be replaced by the model talking itself into work.
- Spoken commands now tell you what happened to them: a green "Sent to your companion" confirmation when the line
  reaches it, and a specific notice when it does not — the command was too long, the companion could not take it that
  fast, you have no companion nearby, it is too far away, or there is no connection to the server. A spoken command
  that is too long is never shortened into a different order.
- A reloaded batch that is already cooking, or a transfer that already took its items, now carries on from where it
  stopped instead of starting over, so nothing is loaded into a furnace or withdrawn from a chest twice.

### Fixed

- An order that was queued but never started now says why: if the step is refused when it is finally due — its tool
  is gone, your permission was revoked, or the request no longer fits the world — the Tasks list gets a failed row
  naming the step and the reason, the companion hears about it on its next turn, and the next queued order still runs.
  Nothing is built, moved or spent by the refused attempt.
- A planned order that stops halfway now says what it really did: a delivery that handed over three of eight wheat and
  then lost you reports the failed step and the counts, both in the plan notice and in the Tasks tab, so the next try
  asks only for the five that are left instead of starting over.
- The companion no longer treats talk about trading as permission to spend. A quoted line, a refusal ("don't sell my
  wheat"), a hypothetical, advice or a question ("should I buy a map?"), and a plan it has only shown you, all leave
  your items alone; a trade goes through only after you plainly tell it to buy, sell or barter.
- Two voice commands spoken one after another are both delivered, in the order you said them, even when the second
  one finishes recognizing first; a recording still being recognized is no longer thrown away when you start the next
  one, a settings change still drops it, and at most three can wait, with a clear notice for the fourth.
- A chest that is full of one item but has a stack with room left in it now takes more of that item, and a chest whose
  contents were recorded before the mod counted its slots is no longer treated as empty: the companion opens it, sees
  how much room it really has, and moves on to another chest instead of leaving your items in the wrong place.
- When a full inventory needs room for a gathering or crafting order, the companion now walks to a chest and opens
  it like a player instead of putting items into a container from a distance: a locked, blocked or unreachable chest is
  left untouched, a second one is tried, and the container that received the extra stack is remembered so you can find it.
- Moving items between two containers now delivers exactly the stacks it took out: a tag such as `#minecraft:planks`
  moves the source's birch while the companion's own oak stays in its bag, a target that can hold only part of the
  move returns the rest to the source and reports how much arrived, and after a reload the withdrawn items — not
  whatever the bag happens to match — are the ones deposited.
- A condition about elapsed time or walked distance now measures that plan's or that step's own progress:
  an order given in a long-played world no longer counts the world's age, two queued plans keep separate
  clocks, walking through a portal is not counted as travel, and after a reload a partly walked route needs only
  the distance that is left.
- A condition about nearby blocks now answers about the place the companion actually stands in: walking away, changing
  dimension, breaking the last matching block or placing a new one changes the answer at once instead of reusing a
  stale one for a few seconds. A large search that cannot cover the whole area in one tick waits and says it cannot
  tell yet rather than claiming nothing is there.
- A step that waits for another plan or goal to finish now runs when that plan or goal completes, even after it has
  left the active list and after a reload, instead of waiting forever at exactly the moment its prerequisite was met.
  A plan that waits on itself is refused with a clear error.
- The companion no longer acts on a condition it cannot check yet. If a plan asks "is this block there?" about a
  place that is not loaded, it waits and says so in the task panel instead of taking the opposite branch, skipping the
  step or repeating work; once you load the area it picks the right branch, once.
- An urgent conditional order such as "if I have diamonds, make a pickaxe, otherwise keep tidying" now starts as
  soon as it is the most important work at hand, instead of waiting behind every queued chore that can already run.
  While its condition cannot be met yet, those chores still go ahead.
- Pausing a plan or a single step now stops the action that is already under way at the next tick, so the companion
  no longer says it paused and then places another block or moves another stack. Other ready work can go ahead while
  the paused action keeps its place, and it continues from where it stopped when you resume it. A deferred conditional
  step is now neither done nor skipped until its delay and condition have passed.
- Pausing or resuming one piece of work no longer takes hold of another that happens to carry the same number. A plan
  and an unrelated single job can now be paused, deferred, resumed and finished independently, and that stays true after
  a reload, where an older save that could mean either one keeps both held and says which numbers it could not tell
  apart.
- Correcting the companion no longer has to wait for an answer you have already replaced: "no, build it out of
  stone" drops the reply still being written and starts again from the correction, instead of the old plan being
  carried out or the correction being answered with facts that no longer apply.
- A job failing in the background no longer costs you the answer to an unrelated question. The failure is reported
  the next time the companion speaks, rather than replacing a reply about something else with a second model call.
- When a reload leaves the companion unable to tell what it already did, it now stops that one job and says so,
  instead of quietly repeating the request and moving your items a second time.
- Withdrawing a player's trust now stops the work they already gave: the companion puts down a task that player
  started, so nothing more happens in their name after you untrust them.

## [0.226.7] - 2026-11-24

### Fixed

- "Mine this block" now means the block you were pointing at when you said it, even if the answer arrives late and
  you have already looked elsewhere. The companion acts on that block and leaves the one you later looked at
  untouched; if the block was replaced in the meantime, or the companion ended up in another world, it says so and
  mines nothing rather than digging up whatever is there now.

## [0.226.6] - 2026-11-23

### Fixed

- "This block", "where I stand" and "save this spot" now always mean the player who said them. When that player has
  left or is out of reach, the companion says so or asks for coordinates instead of quietly using your aim or its own
  feet, so a guest's order can no longer describe or save something in your place.

## [0.226.5] - 2026-11-23

### Fixed

- "Come to me" no longer sends the companion walking toward your coordinates in the wrong world. If you cross a
  portal while the order is waiting, it says it cannot cross dimensions and stays put instead of digging or building
  toward numbers that mean something else here; an ordinary walk in the same world works as before.

## [0.226.4] - 2026-11-23

### Fixed

- The companion can no longer start work it was not offered for that request. A tool call that arrived from earlier
  conversation or from another turn is refused with an explanation and nothing happens, instead of a walk, a
  build, a trade or a saved skill starting out of context; when the tool exists but its group was hidden, the reply
  says which group to ask for first.

## [0.226.3] - 2026-11-23

### Fixed

- The Tasks tab now says what went wrong when a queued step is waiting for another attempt: beside the countdown the
  row keeps the reason the last attempt failed, and that reason stays visible once the retry is ready to run again.

## [0.226.2] - 2026-11-23

### Fixed

- Saying a short order out loud now works the way typing it does. "Stop", "follow me", "stay" or their Russian
  equivalents spoken through push-to-talk or the wake word take effect at once, without a model request, so they no
  longer wait for the provider or fail while it is offline. Anything else you say still goes to the model as before.

## [0.226.1] - 2026-11-23

### Fixed

- A companion interrupted in the middle of a walk, jump or swim now stops where it is. When an urgent order replaces
  queued work, when a fight, a meal or a self-care moment takes over, or when you open its inventory, it no longer
  finishes the step it had already started and does not slide on afterwards; a fall or a float at the surface still
  finishes.
- The interrupted work resumes from the place the companion actually stands, so a walk, a climb or a swim picks up
  where it was left rather than where it would have been.

## [0.226.0] - 2026-11-23

### Fixed

- A companion you paused stays paused after the world is reloaded and after you log back in, instead of quietly
  going back to work the moment the game starts.
- Logging out now stops the companion where it stands. It no longer finishes the walk, leap or swim it had already
  started while you are away, and it picks that work up when you return.
- Stopping or clearing work also cancels a task the world was still waiting to resume, so the companion cannot start
  it later on its own.

### Changed

- The companion menu now says why no work is running — paused by you, owner away, a temporary hold such as combat or
  self-care — instead of leaving the idle state unexplained.

## [0.225.0] - 2026-11-23

### Changed

- Asking for a half-built structure again now carries the new instructions instead of ignoring them. Options given on
  the resumed build — clearing the site, gathering missing materials, the parts to build — apply to the rest of the
  work, while an option left out keeps the saved value, so repeating the call simply continues. A different `facing`
  is refused once the build has already placed something, and says how to start a new one instead of turning it.
- Building the last preview of an interrupted structure now follows the previewed options rather than the ones the
  interrupted run started with.

## [0.224.0] - 2026-11-23

### Added

- A structure preview now describes exactly the build it is asking the owner to approve. `preview_structure` takes
  the same clearing, gathering and parts options as `build_structure`, bills only the blocks that are still missing,
  and shows the outline of the selected parts. The new `build_structure` option `use_preview=true` builds that previewed
  site and those options, even if the companion has walked elsewhere in between.

## [0.223.2] - 2026-11-23

### Fixed

- A full bag no longer turns a finished furnace into a drop on the ground: the companion keeps what fits, leaves the
  rest in the furnace, and says how many items are still there. Collecting and waiting out a smelt both report a
  blocked result instead of claiming an output that never reached the bag.
- A campfire now counts only the food it cooked. An unrelated item lying next to the companion is no longer picked up
  and counted as smelting progress.

## [0.223.1] - 2026-11-23

### Fixed

- Two furnaces at the same coordinates in different dimensions no longer overwrite or clear each other's job.
  Collecting waits for, and reads, only the furnaces in the companion's current world; a job in another world is
  named as a blocker instead of being read through an unrelated block at the same spot. A station that was replaced
  or now holds a different item is reported and left untouched rather than collected as the job's result.

## [0.223.0] - 2026-11-23

### Added

- A reply now reaches the players the conversation is meant for: typed chat is public, push-to-talk and its
  reply stay private to the speaker, and anything the companion starts is heard nearby. The recording HUD says
  that push-to-talk is private.

### Changed

- A circle around a point or a mob now reports the waypoints it really reached. A blocked arc gets one wider and one
  narrower safe bypass and, when those fail, the result says how much of the requested orbit was covered instead of
  claiming a complete lap.
- Smelting a large batch no longer lets the plan move on with nothing collected: when the next step needs the
  result, the companion stays at the furnace until the finished items are in its bag. Asking it to collect waits for
  the furnaces it loaded instead of coming back empty, and names a furnace that was removed, ran out of fuel, cannot
  be reached or is still cooking at the deadline.
- A batch the stations cannot all take no longer counts as loaded: the answer says exactly how many items never
  started and why, and a load-and-leave request still starts everything it was asked to start.

### Fixed

- Fetching an item from storage now tries the nearby containers in turn instead of stopping at the first empty,
  locked or protected one, and takes an amount split across several containers in one trip.
- A bed or door that the game placed half-orientated is now repaired and checked as one pair before the companion
  counts it; a blocked or protected neighbour makes the build report it instead of leaving a stray bed half behind.

## [0.222.0] - 2026-11-23

### Changed

- A goal now keeps the order that created it and must account for every requested item, quantity, recipient and
  requested build part before it can be finished; a free-form criterion no longer counts as proof on its own.
- Delivering an item is proven by the companion's own hand-over rather than by stock the owner already had, and a
  partial owner pickup is reported separately from the share the companion keeps.

## [0.221.10] - 2026-11-23

### Changed

- A world with many companions no longer stutters at startup: saved companions are restored a few at a time per tick instead of all at once, and stale test worlds can no longer make a test run look reproducible.
- Exploring more companions no longer grows the terrain-sampling work each window: at most four companions are sampled per pass in a stable rotation, and each still keeps its own eight-column budget.

## [0.221.8] - 2026-11-22

### Added

- Incoming help and handoff requests show their conditions and accept or decline actions. Use `/friendai coordination` to see live requests again.
- Release verification exercises real client connections, appearance and voice reconnect with scripted audio, plus a launch with optional menu integrations disabled.

### Fixed

- Handoffs check both inventories and the meeting point before moving the full offered quantity.
- Leading animals reports blocked routes and animals that cannot catch up. Cancelled work returns only leads still attached by that task, and fence ties respect protection.
- Extinguishing a moving mob follows its identity and verifies that its fire is out.
- Reopening the companion menu during throttling keeps the subscription active. Losing operator access clears cached diagnostic text.

## [0.221.7] - 2026-11-22

### Fixed

- Plans attach only to the matching goal requested by the owner. A delayed planner response cannot attach to a changed or replaced goal.

## [0.221.5] - 2026-11-18

### Fixed

- Tool calls and queued plans validate nested arguments and reject non-finite numbers. Fire and honey tasks reject incomplete coordinates before selecting a target.
- When asked to turn off a powered button, the companion waits for vanilla release. Lever tasks still verify the state after a single use.
- Abandoning a goal with an explanation now records why it ended in goal memory and the teaching outcome.
- Custom skin updates save the image and model type together. Upload validation, saved skin recovery and viewer disk reads run off the server thread.
- Brewing reports how many potions reached the companion's inventory, what remained in the stand and what each batch used. Station tools report required and spent levels separately, and the inventory tool shows XP and equipped items.

## [0.221.4] - 2026-11-18

### Fixed

- Delivery diagnostics identify missing or reserved stock, an unavailable owner, a blocked route and a failed handover.

## [0.221.3] - 2026-11-18

### Fixed

- The companion rests beside its owner when no useful work is ready. Free-time status shows rest, waits and blocked needs. The watchdog no longer repeats idle messages or bypasses the director's retry limits.

## [0.221.2] - 2026-11-18

### Fixed

- Task history distinguishes cancellations and timeouts from other failures. Cancelling work no longer triggers failure recovery, and inventory changes count as task progress only when the task records the work.
- Item acquisition forgets a remembered resource site after directly confirming it is empty. Unreachable, obscured or unloaded sites remain in memory.

## [0.221.1] - 2026-11-18

### Fixed

- A stalled model reply ends at the configured request timeout, even if the reply has already started streaming. An invalid provider completion reports an error so the companion can answer the next message.

## [0.221.0] - 2026-11-16

### Added

- **Simple Voice Chat** in Settings → Voice → Synthesis (`voice.tts.playback`, Auto by default): with the optional Simple Voice Chat mod installed and connected, the companion's spoken replies play through it from the companion's position, so Sound Physics Remastered adds reverb and muffles the voice behind walls, and the wake word listens to what you say in voice chat instead of opening the microphone a second time. Remove the mod, or disconnect, mute or switch off voice chat, and the built-in output and microphone take over on their own; Off never uses the mod.

## [0.220.2] - 2026-11-15

### Fixed

- The companion waits to land before plotting a walking route, turns toward its first step before walking and keeps moving through vertical descents.
- The companion centres itself over the supporting block before jumping to place scaffolding, so it can start the climb from the edge of a ledge.
- If a scaffold block is protected or unreachable, the companion still removes the other scaffold blocks it can reach and reports any that remain.
- In Creative mode, the companion can fly upward inside a one-block shaft to place a block below itself.
- At night, the companion only starts a shelter reflex when it has a known home to head to, torches and a dark interior to light, or enough blocks to build and enter a shelter nearby. Missing torches no longer prevent it from eating when its health is low.

## [0.220.1] - 2026-11-15

### Changed

- The planner gets 40 seconds per call instead of 20, so a slower planning model can finish instead of leaving the companion to its fallback.

### Fixed

- A planner call that runs past its timeout is retried like any other transient provider fault instead of ending the shift on the first timeout, and the companion says the planner did not answer in time instead of telling you to check the API key.

## [0.220.0] - 2026-11-14

### Added

- Asked for an item it does not carry, the companion first looks through the chests and barrels within sixteen blocks that it has not opened in the last five minutes, and takes the item from the one that holds it, before deciding it must craft, mine or hunt it. The new `check_containers` order does the same on request.
- For five minutes after the companion opens a container it still sees what you put in or take out; after that it remembers the contents as possibly out of date and says so, until it looks again.
- A generated house takes `"windows": "none"` for solid walls and `"door": "none"` for an open doorway, so "build a small plank house" no longer stops for a missing door and glass panes.

### Fixed

- The companion waits to land before jumping onto scaffolding, so a tower build can continue after approaching the pillar over a step. If a scaffold occupies a planned cell directly under its feet, it checks the landing before taking the scaffold down.

- The companion now notices dead bushes, flowers, saplings and other thin plants its eyes pass over, so "take the bushes we are standing on" finds them instead of answering that there are none nearby. A plant behind a wall stays unseen.
- An idle companion near a villager or wandering trader it cannot reach no longer walks to it every ten seconds and no longer interrupts the conversation to report it; it checks each trader's offers at most once every five minutes, quietly.
- The companion breaks a cactus from a safe distance. It used to look for a place to stand for minutes and give up, because the cells right beside a cactus hurt.
- A companion respawning at the world spawn no longer suffocates when that spawn lies inside sand or stone, as it often does in a desert; it appears on the nearest free surface instead.
- Flowers, grass, crops and other thin plants are noticed whenever the companion's line of sight passes over them, and "pick the flowers" or "find a cactus" can now search the surroundings instead of failing with "no search strategy".
- Asked about a block "near us" that stands a little farther than the model looked, the companion is told where the nearest one is instead of answering that there is none.
- The lighting skill now says plainly that it placed no torch on ground that is already lit and points to placing the torch directly, so "put a couple of torches here" in daylight is not answered with a promise and nothing placed.
- The obtain skill tells the model that plain "stone" means cobblestone and iron ore means raw iron, so these orders no longer fail looking for the smelted block or for ore only Silk Touch can keep.
- "Chop some wood" right after the companion was summoned looks around for up to fifteen seconds before saying there is no tree, instead of giving up after five beside an oak in plain view.
- An order is no longer swallowed by a plan whose conditions skip every step ("if you have a pickaxe, mine stone" for a companion without one): such a plan is refused when it is queued, so the companion plans the work again instead of reporting success with nothing done.
- "Get some stone" no longer fails with "exploring is off" right after a summon: the obtain skill tells the model to keep exploring on unless the player forbids leaving the spot.
- One-step orders such as "get some stone" or "get iron ore" are no longer sent to the planner as if they were several jobs: a single word now counts as one kind of work, even when two vocabulary entries match it.
- "Make some planks" or "plant carrots" are no longer taken for a request to draw up a plan; "plan", "then" and the other ordering words count only as whole words.
- "Bring me eight planks" now ends with the planks handed over: the companion sees its giving tools for "bring" and "fetch" orders, and the obtain skill tells it to queue the hand-over after getting the item.
- "Plant wheat" with a hoe and seeds beside water now hoes the grass and sows it: naming a crop for a farm pass tills soil next to water unless told not to, where it used to answer "nothing to do".
- Taking an item from storage during an obtain order goes to the chest the item was seen in, not to whichever chest is nearest.
- The companion no longer stops remembering the chests it opens once it has looked at a lot of the world: the oldest memories make room instead.
- A farm pass that finds nothing in its radius, and its preview, now say where the nearest ripe crop, empty farmland or soil beside water is, so a too-small guess around the companion is corrected instead of ending the order.
- Asked about a block it has not seen yet, the companion takes a bounded deliberate look and records only what its eyes reach; if the look cannot finish, it says so.
- A mining order takes a bounded deliberate look for unseen targets within its requested radius before searching farther away.
- "Plant wheat" with nothing to plant right around the companion now walks to the nearest grass by the water within sixteen blocks and plants there, instead of asking whether it should.
- "Pick the flowers" or "clear this sand away" no longer stop after one block: an order with no number takes every matching block in view (the new `all_nearby` mode of mining), and a job that was asked for fewer says how many are still in view.
- Right after finishing a job the companion reports on it and can carry the order on, instead of opening small talk in the same breath and asking whether to continue; its own subjects now wait ten seconds after a job's report.
- A farm pass without a specified centre can walk to the nearest soil; explicit coordinates and remembered places keep the pass within their requested area.
- "Harvest the wheat" takes the whole field when the plot lies on the edge of an unbounded pass: the pass follows the field for up to three more passes instead of taking two ears and saying nothing ripe is left.
- The companion wins a fair melee fight: its sword now recharges on every tick of the fight, as a player's does, instead of only while the enemy is in reach, so a husk that kept knocking it back no longer out-hit an iron sword and killed it.
- The companion no longer destroys an ore it cannot harvest: told to mine a diamond (or any valuable block) while carrying only a wooden pickaxe, it now refuses, leaves the ore whole and says it needs a better pickaxe first, where it used to break the ore and lose the diamond.
- "Dig a 3x3 pit, 2 deep" digs two layers of earth: a shaft down started from where someone stands begins with the ground under their feet, where it used to spend its first layer on air.
- A second resource search in the same order no longer fails on its first step: resuming a search that had already started skipped straight to "nothing left to search", so getting a stone tool set from buried stone sometimes stopped halfway.
- "Find something to eat", "I'm hungry" and their Russian forms now show the food tools, so the companion hunts the cows beside it instead of asking for cooked meat it cannot make and giving up.
- "Stop, that's enough" in the middle of a long job now sticks: an unfinished goal no longer wakes the companion a minute later to start the same work again. The goal waits until you give new work, and `/friendai stop` does the same.
- The companion now mines a block that stands on or beside sand, red sand or gravel — a dead bush in the desert, an ore next to gravel — and sand or gravel itself. Such a block used to be reported as unreachable after a long wait. Only a falling block directly over the companion's own head is still left alone.
- A number or an on/off value the model wrote in quotes (`"count": "2"`) is accepted in a tool call, a plan step and a queue edit instead of failing the order.
- When the model calls a tool that was hidden for the current message, the companion loads that tool's group for the rest of the turn, so a refused call can be repeated correctly instead of failing again and again.
- Russian orders with "take", "pick up", "chop", "mine" and "collect" verb forms, and English "take", "grab", "cut" and "break", now keep the gathering tools available; "eat" and "sleep" orders show the eating and sleeping tools.

## [0.219.0] - 2026-11-14

### Changed

- Gathering now measures what the next step really needs before deciding that space is short: it counts the room left in a stack it is already carrying, the slot an ingredient frees when the recipe consumes it, and the expected drop of a mined block.

### Fixed

- The companion no longer reports a full inventory while a carried stack still has room for the item it is about to gather, so a 63-item stack takes the 64th without opening a chest.
- Crafting no longer stops in a full bag when the recipe consumes the very stack its result will occupy.
- When a step genuinely needs a free slot, the companion moves only the unrelated stacks it must into a nearby container instead of unloading the rest of the bag.

## [0.218.0] - 2026-11-14

### Added

- The companion now remembers the last few lines of your conversation after a restart, a death or a re-summon: a follow-up like "and the other one?" can refer to the exchange just before it. Only lines you actually heard are restored, at most four exchanges, and clearing the conversation in the memory tab removes them for good.

## [0.217.0] - 2026-11-14

### Changed

- A request can no longer overflow the model: the system prompt, the recent conversation and the tool descriptions now share one conservative budget, the oldest finished exchanges and optional tool groups give way first, and a request that still cannot fit is answered with one clear line instead of a failed network call.
- A plan the companion queues without saying anything is acknowledged once and starts immediately, without an extra round trip to the model.

## [0.216.1] - 2026-11-14

### Fixed

- The companion no longer says that work started before the tool call that starts it is accepted: a reply that arrives with tool calls is spoken only after every call succeeds, so a refused order is answered by what really happened.
- Streamed speech no longer announces a start before the call is accepted; only ordinary conversation streams its first sentence ahead of the complete answer.
- A successful step inside a plan is no longer narrated separately: the plan's final result is the one line the owner hears, while direct tasks, failures and blockers keep speaking.

## [0.216.0] - 2026-11-14

### Changed

- Repeating the same failing tool call in one answer no longer repeats the work: an identical call is retried once, then reports the earlier failure and asks for different arguments or a changed world.
- `excavate` now says when a requested count was larger than the region and what number it actually mined to.
- Tool guidance now explains when to use `find_blocks`, `known_resources` and `search_resource` instead of one another, and that handing items to the owner is a delivery, not storage.

## [0.215.0] - 2026-11-14

### Changed

- `find_blocks` now says what it actually knows about each listed block: whether it is observed now or only remembered, how old the sighting is, whether its chunk is loaded, and whether a stance could start it today.
- A failed mining or excavation job now names the exact cause in its result — an obstructed way back, missing support blocks, a stance that cannot see the block, or a target that cannot be taken — instead of only "unreachable".

## [0.214.4] - 2026-11-14

### Fixed

- A blocked job can no longer spawn a chain of unrelated jobs. After three failed attempts without a new fact the companion stops starting work for it, says in one line what blocks it and asks the owner for a decision; a changed world fact, an applied repair or the owner's own answer lets it try again.

## [0.214.3] - 2026-11-14

### Fixed

- A dig that cannot be safely exited now says why: the companion names the exact step of the way back it refused — a stale or unloaded route, a blockade in the tunnel or missing support material — instead of reporting one vague "return route blocked or unknown".
- A companion that failed to reach one kind of stone now tries another valid stone or a different site instead of digging the same unreachable hole again, while still retrying a source that is the only way to get the item.

## [0.214.2] - 2026-11-14

### Fixed

- A companion that is pressed against a wall, pushed sideways or shuffling in place no longer looks like it is walking: it notices the missing forward progress within half a second, tries a jump, and then finds another route instead of waiting out the step.

## [0.214.1] - 2026-11-14

### Fixed

- The companion no longer confuses worlds: a "welcome back" line is said only in the world the owner actually left, and a dismissed or reloaded companion stops holding on to the surroundings it saw last session.

## [0.214.0] - 2026-11-14

### Changed

- A resource search now survives a restart: the companion continues the same trip with the budget it already spent instead of starting over or giving up, reacquires only the chunks its next leg needs, and walks home with a find it had already made. A save written before this change still retries the search without resetting its spend.

## [0.213.2] - 2026-11-14

### Changed

- Several things that used to run in one server tick now share it: a second open companion menu no longer rebuilds every snapshot at once, a large owner-record save is spread over several ticks, and the companion menu and the perception tool reuse one detailed look per tick, so a busy world stays smooth while the menus and saves stay current.

## [0.213.1] - 2026-11-14

### Changed

- Stopping the companion's speech now takes effect at once: the reply that was being synthesized is cancelled instead of being left to finish and delay the next one.
- A voice service answer is read in bounded pieces and refused as soon as it grows past the limit, so an oversized answer can no longer stall the game while it is buffered.

### Fixed

- Holding push-to-talk no longer has its recording cut short while the wake word is armed.
- Starting, stopping and closing the microphone no longer runs on the game thread, so a slow audio device cannot freeze a frame, and a read that was already under way cannot leak into the next recording.
- A microphone that cannot be opened is reported once and retried later instead of failing again on every tick.

## [0.213.0] - 2026-11-14

### Added

- `set_routine` accepts `report: true` when the owner wants to be told after every successful run; a routine is quiet on success by default.

### Changed

- A scheduled routine now runs when its time comes even if a queued order is only waiting on the world, a retry or your decision, which used to postpone it indefinitely; work that can start right now still goes first, and the companion's pause still stops everything.
- A routine that fails tells you once with the reason instead of repeating the same line every time it runs, and the next success clears it.

## [0.212.4] - 2026-11-14

### Changed

- A large build no longer freezes the game while the companion checks the site: it reads the footprint a small slice at a time and reports whether it is checking the site, gathering materials or placing blocks.

### Fixed

- The companion saves its build progress in the background, so a big scaffold no longer stalls the game to write the resume file, and a save that fails no longer stops the build.

## [0.212.3] - 2026-11-14

### Fixed

- A companion that stops following its owner, because the owner logged out, changed dimension, or can no longer be found, releases the chunk its long-distance route was keeping loaded instead of holding it until the lease expires.

## [0.212.2] - 2026-11-14

### Changed

- The activity log distinguishes an ordinary progress sample from an intentional wait or a stalled task, and records how long a turn took, how long the provider took to answer, how long work ran before progress, and how long work ran before it was cancelled.

### Fixed

- A companion waiting quietly within its follow distance is no longer reported as making no progress.

## [0.212.1] - 2026-11-13

### Fixed

- Underground acquisition immediately recognizes loaded blocks face-adjacent to the companion's successful excavation, even when the geometric sight queue is full.

## [0.212.0] - 2026-11-13

### Changed

- The companion can gather a complete tool set in one shared batch, prefer useful reachable resource sites, return safely from below ground, and deliver the owner's share while keeping its own.

## [0.211.3] - 2026-11-12

### Fixed

- The companion centers itself before pillaring up, so a neighboring overhang no longer blocks a jump from a clear shaft.
- Underground searches can try another safe descent after a blocked step. Excavation reports unfinished cells and keeps fallback digging within the depth of the work.
- A carried crafting station can use a valid adjacent spot beneath a canopy.
- Greetings and recovery events send fewer tools to the model. A newly failed task updates the reply before the companion reports or acts on stale information.
- Plan recovery explains why an automatic replacement was skipped and guides the companion through repairing the existing queue. Planning instructions cover each requested delivery and distinguish blocks from their drops.
- Task logs retain final summaries and link nested work to its execution. The server stream and its file header share a boot ID and use the actual world folder name.

## [0.211.2] - 2026-11-08

### Changed

- Task logs now explain progress, waits, mining refusals and uncollected drops. Server clock gaps name the interrupted task; periodic state records use progress events, with snapshots reserved for stalls.

### Fixed

- A staircase dug with `excavate` is now a walkable passage: it is always at least three blocks high and the companion carves it from inside its own cross-section instead of opening a side tunnel for every step.

## [0.211.0] - 2026-11-07

### Added

- `agent.plannerMode` chooses when the companion drafts a plan before acting: `auto` by default, `off` for no planning at all — owner orders, goals, troubled plans and free time then use the model or the deterministic fallback — or `always` to plan every actionable order, for diagnosis.
- `mine_blocks` searches once for a target it has not seen, and `obtain_items` accepts the `item` and `count` arguments described in its documentation.

### Changed

- The companion drafts a plan at most once per turn, before it answers, and never again after it has queued one.
- A goal the companion sets for itself no longer makes it stop to draft another plan before acting, so a simple order starts moving sooner.
- The planner's default timeout is 20 seconds (adjustable 5–120), and `agent.plannerRetries` now means the total planner send attempts; a plan the planner rejects is never sent again, while a transport fault inside one send is still retried by the HTTP layer.
- The companion mines an item it can mine instead of crafting it from a rarer ingredient, and a batch that cannot make a needed station tries the next recipe route instead of failing.

### Fixed

- A partly felled tree is reported as a success that names the logs left standing, instead of as a failure that hides the work done.
- An excavation that cannot reach its next cell digs down one safe cell, at most three times, before it gives up with a clear reason.
- A task that crashes now names its exception class and a redacted message instead of a generic error.
- Tool arguments written in their documented alias form are accepted in plans and queue edits, not only in a direct call.
- A long search for a block, or an excavation waiting on a stalled approach, no longer trips the progress watchdog as if it had stopped working; the ordinary task timeout still applies.

## [0.210.0] - 2026-11-07

### Added

- Plan repair understands the tools it plans with: the planner is told which plan it repairs, which step comes next, and each tool's exact argument format.

### Changed

- A streamed reply that stops before the provider finishes is treated as incomplete instead of being spoken or acted on, and stopping a reply now stops the provider request and any fallback it had started.
- The companion no longer asks the planner for a repair that could not be applied; it reports why the plan cannot be patched instead.
- A failed plan's repair now replaces the step that failed, so the plan can continue instead of staying stuck on the same failure.
- Retrieved memories name whose fact each one is, and the selected block stays within its text budget.

### Fixed

- A free-time plan drafted for a companion that died or was dismissed is no longer queued on the replacement body.
- Changed transcript limits apply to already open conversations instead of waiting for a restart.
- Every persistent store now reports a failed write or read-only protection in the companion log and in `/friendai diagnose`.

## [0.209.6] - 2026-11-07

### Fixed

- Resource searches can find a visible block even when an older remembered location is empty or hidden.
- A batch of crafts no longer repeatedly gathers the same missing crafting station.
- Routine recovery and achievement chatter no longer interrupt an active order unnecessarily.

## [0.209.5] - 2026-11-07

### Fixed

- Short trees that need a small climb are cut from the base instead of switching to the crown.

## [0.209.4] - 2026-11-07

### Fixed

- Small trees are cut from the base, and a tree log under the companion can be cut when the fall is safe.
- Streamed voice replies no longer repeatedly read growing fragments of the same sentence.

## [0.209.2] - 2026-11-06

### Fixed

- A companion can mine the last block of a column even when that block is the one it stands on, instead of stopping one block short.
- A companion that walks through a portal into another dimension no longer loses its place in the owner's index, and the trip reports the landing it actually got.
- A companion that respawns on its death spot now collects the drops there instead of reporting that it cannot get back to them.
- Water at the companion's own feet is put out instead of being reported as unreachable.
- A companion that cannot see a block it was asked to mine now says the block is covered instead of calling it unreachable.
- A companion told to reach a moving creature no longer stalls one step away from it.
- A companion following you no longer stops several blocks short when you stand over a hole or a drop; it walks to your side on your own level instead.

## [0.209.1] - 2026-11-06

### Fixed

- A task queued by a tool call without a player identity is no longer cancelled before it starts.

## [0.209.0] - 2026-11-04

### Changed

- Ordinary orders with enough context can be answered and queued in one model request. Complex orders may still use the preliminary planner; missing context, clarification and repair can require follow-ups.

### Fixed

- A speech failure no longer leaves the companion stuck thinking until you stop it manually.
- A plan the companion has already queued is no longer planned again.

## [0.208.5] - 2026-11-04

### Fixed

- The companion's replies are voiced again: a streamed reply now passes the owner-presence wrapper and carries a valid, fresh stream identity, so the speech client no longer drops it as stale or duplicated.

## [0.208.4] - 2026-11-04

### Fixed

- The companion no longer promises to put out a fire on you when it has no water to do it with; it says it cannot help instead of starting a task that fails at once.

## [0.208.3] - 2026-11-04

### Fixed

- After you die and respawn, the companion menu, voice input and companion settings keep working instead of going silent for the rest of the session.

## [0.208.2] - 2026-11-04

### Fixed

- Wood gathering now fells one whole tree before moving on, clears the leaves between it and a log, and leaves no half-cut trunk behind.
- A pointed log is taken down with its whole trunk, and a tree with long side branches is climbed from a column that reaches every branch.

## [0.208.1] - 2026-11-04

### Added

- The movement overlay shows excavation work: the cells still to dig, the current cell and the catch platform under a drop.

### Fixed

- The operator movement overlay no longer blanks intermittently: a brief server stall, a dropped request or one failed drawing call no longer hides the route and the block highlights for the rest of the session.
- Looking away from the work no longer hides its cells, and a task that reports both action targets and a work set now shows both instead of one replacing the other.
- A task whose debug information fails no longer breaks the overlay or the server tick, and switching the overlay on when the server cannot accept it says so instead of showing a switch that does nothing.

## [0.208.0] - 2026-11-04

### Changed

- **Show my companion through walls** now belongs to the world: each save remembers its own switch, it starts off in every world, and turning it on in one save no longer turns it on in another. Change it with the **Outline** switch in the companion menu or the **Companion outline** key; the **Display** settings no longer offer a second, client-wide copy.

## [0.207.0] - 2026-11-04

### Added

- The companion plans a multi-step order before it starts working, and keeps repairing a plan whose step failed instead of asking you after one attempt.
- An order to a companion whose last plan failed is now replanned even when you had set no goal, and a plan the planner cannot deliver falls back to the companion acting on its own.
- Route and planner decisions are recorded in the world log, so "why did it do that?" has an answer without reproducing the turn.

## [0.206.0] - 2026-11-04

### Changed

- `clear_area` walks to a water source instead of only taking the sources within arm's reach.
- One `clear_area` call is limited to five minutes of work and says how many cells are left for the next pass.
- `clear_area` picks up what it breaks instead of leaving the drops on the ground.
- The companion no longer claims that one `clear_area` call clears an area larger than it does.

### Fixed

- `clear_area` no longer stops clearing snow and stray blocks because some leaves were out of reach.
- Clearing an area that holds only lava, flowing water or water you asked to leave no longer reports the job as failed.
- `clear_area` no longer generates terrain to read an area that is not loaded; it reports the unloaded part.
- `place_block` at a target in unloaded terrain reports it instead of generating the chunks to look at it.
- `light_area` counts a torch you are holding and cannot be asked for an unbounded radius.
- `light_area` no longer spends torches on open, sunlit ground and no longer misses a dark spot behind a wall.
- Clearing a bare patch of ground no longer reports the job as failed because the block under the companion's feet was left alone.

## [0.205.1] - 2026-11-04

### Changed

- The companion no longer plans a leap from under a ceiling and no longer digs a step it cannot climb: a heading, a dug route and a rising swim are measured against what the body can really clear, and blocks a dig brings down are cleared top-down so none drops into the space just opened.
- A closed door on the route is opened and walked through instead of being treated as a wall and planned around.
- The companion flies to a destination farther than 60 blocks by chaining bounded legs, and keeps following you in flight when you move: it adopts the new point once its current route has been flown instead of restarting the search every tick.

### Fixed

- The companion is no longer "reached" through a wall or a level above it: a chest, button or block behind a wall is out of reach, a `go_to` point counts as reached within one block instead of three, and reaching an entity compensates for its height, so it walks up to a target on a slab or above the foot of a pillar.
- Pausing stops the body where it stands: a step, leap or swim already under way no longer carries it a block further.
- A portal trip that never changes dimension now fails with a clear reason instead of hanging until the task watchdog gives up.

## [0.205.0] - 2026-11-04

### Added

- Ask for a set of items at once and the companion gathers every raw material for the whole set once, then crafts them all, instead of mining the same resource again for each item: a tool set now costs one trip for cobblestone.

### Fixed

- The companion knows what its own finished plan did: the summary it reads afterwards names each step's result, so it no longer hands over a second tool set because the first delivery looked like it never happened, and `queue_show` can re-read a finished plan.

## [0.204.2] - 2026-11-04

### Fixed

- The companion no longer jumps at a block two blocks high when it stands on a carpet, a slab, a snow layer or a path: a climb is planned by the real height of the surface under its feet, so it takes the step or the walkway instead of hopping against a wall it cannot reach.

## [0.204.1] - 2026-11-04

### Fixed

- The companion hands over what you asked it to make: it walks over and drops the items at your feet instead of asking whether it should, and a tool it swapped out mid-job is picked up rather than reported missing.
- Stone it mined for your tools no longer disappears into a pillar: a climb, a bridge or a catch platform leaves the material your plan still needs in the bag and says what it is short of, and a deposit keeps it too.

## [0.204.0] - 2026-11-04

### Added

- The companion now knows what you carry and wear: its view of you names the item in your off hand and every armor piece on your head, chest, legs and feet, so it can answer what is in your other hand or tell that you have no chestplate on. Your main-hand stack is reported with its count, and out of sight it still knows nothing about your gear.

## [0.203.0] - 2026-11-04

### Changed

- Logs now live with the world they describe: each save keeps its own tree under `<world>/friendai/logs/`, so the companion in one world can no longer search another world's records, and heavy play in one world no longer prunes another world's history.
- `/friendai logs path`, **Open log folder** and `/friendai diagnose` follow the current world, every log file names its world, and a new `index.jsonl` in `logs/friendai` records one line per world load and close.
- **Stream replies** now has an effect: a provider using the OpenAI-compatible chat API sends its reply as it is generated, so the companion starts speaking before the whole answer exists. A provider or profile that cannot stream is buffered exactly as before, and tool calls are still assembled and executed only from the complete response.

## [0.202.2] - 2026-11-04

### Fixed

- The companion no longer shows or speaks a tool call it typed out instead of performing: such a reply now counts as silence, and a message that also contained a real answer keeps only the answer.
- A social line batched with a failed task, a blocked plan or a goal nudge now reaches the model with its tools, so it can repair the work instead of answering in text.
- A queued action no longer runs after the player who asked for it lost trust: the job is refused with the reason instead of breaking blocks or opening storage.
- A tool or weapon the companion swaps out for a fight or a bite now waits in its inventory, so it is no longer lost when the companion dies, saves or reloads mid-swap; eating also holds the work queue, so a running task cannot empty the hand and be credited food that was never eaten.
- The companion no longer empties a chest whose lid is blocked or that its owner locked: storage is opened through vanilla's own menu check, and a double chest is still read as one container.
- Next and Previous in the trader list now move to the page they ask for instead of sending the first page again; changing the filter or the direction still starts at the first page.
- A free-time plan that arrives after the companion was teleported, dismissed or stopped is dropped instead of queueing work at the new position.
- A skin picked in the appearance tab is no longer uploaded to a different server after a reconnect; the client says the connection changed instead.
- A microphone preview that finishes late can no longer stop a recording that started after it.
- A task that was frozen for another action no longer fails as stalled the moment it resumes.
- Walking a route in short steps now records it on the companion's map; the map compares against the last recorded route end instead of the previous sample.
- A furnace that is only out of view keeps its job: the companion waits until the chunk is loaded again instead of deciding the furnace is gone.
- The local Whisper model is verified and loaded on its own worker, so the first recording no longer stalls the game while a large model starts, and a modified model file is refused before native code sees it.
- Log retention now counts every file on disk, including the ones it has open, and removes each generated digest together with its log; a fileset that cannot fit the configured cap is reported once.
- Opening the companion menu, memory or places repeatedly no longer rebuilds the same snapshot several times in one tick, and those opens now pass the same rate limit as other menu requests.
- Going back for the things a companion dropped walks to the death site first and then picks them up, and a partial pickup keeps the record so a later trip can finish it instead of forgetting the rest.
- Morning and evening routines now follow the day clock: sleeping through the night no longer makes one skip its morning or run at the wrong phase, and `/time set` cannot make the same occurrence fire twice.
- A failing or read-only owner record is no longer silent: the game logs one line per change and `/friendai diagnose` names the store, revision and reason without paths or values.

## [0.202.1] - 2026-11-04

### Fixed

- Recording with a local model that only decodes a finished clip (Parakeet V3, GigaAM v3) no longer closes the game; the clip is transcribed instead of opening a streaming session the model cannot serve, and a streaming-only model is no longer opened as an offline one.

## [0.202.0] - 2026-11-04

### Added

- `/friendai diagnose` now writes one incident bundle with `manifest.json`, `events.jsonl` and `incident.md` beside the existing facts. The manifest states the boot, scope, writer health and exactly what is partial; the report separates executions, failures, last observed progress and goal verdicts, and marks a missing terminal instead of guessing.
- A task's durable records carry a trace and execution identity, so a queued task that starts before its tool result and finishes in a later turn can still be followed, including after a freeze or a restart.
- Provider calls record request size and each HTTP attempt (status, duration and retry backoff) without bodies, headers or URLs; a late reply after a stop is recorded as discarded rather than as a provider failure.
- Mining, pickup, giving and crafting record bounded item-flow evidence, and goal checks publish their verdict separately from the task's own summary.
- `logs_search` filters by trace, execution and request, and the live Log tab shows the same identity prefix in front of each row.

### Fixed

- A flush request now reports a real failure instead of handing back a path: a busy, failed, closed or disabled writer is visible, and shutdown never closes open files from a second thread.
- `/friendai diagnose` no longer crashes the server tick when a diagnostic parent is missing.
## [0.201.0] - 2026-11-04

### Added

- `travel_through_portal` can build and light a nether portal from carried obsidian and flint, walks in, verifies a safe landing, and records a durable `return portal` place so a later return uses the same anchor. A user-named place is never overwritten.
- Hands-free voice: an opt-in wake word with a local detector, a listening indicator, a bounded pre-roll and all eight interface languages. It is off by default; pre-wake audio is never uploaded or persisted.
- Opt-in memory retrieval (`memory.retrieval=lexical`): caller-visible facts selected by a local word match within a bounded budget, with a versioned derived index and immediate invalidation on forget or redaction.

### Changed

- The defaults review records the current values as reviewed and unchanged: the fixed fixtures keep request payloads flat, so no preset is shipped that would imply a tuning the evidence does not support.
- Configuration documentation now names the current server schema 22 and client schema 9.

## [0.200.0] - 2026-11-03

### Added

- Owner routines: one saved timetable per owner with a game-time phase or interval and up to eight existing tool steps. `set_routine`, `list_routines` and `cancel_routine` manage it, and the menu shows the next due time and last result.
- A due routine enters the normal queue, waits behind an owner order, survives a restart, and skips a window missed while the server was off instead of replaying it.

### Changed

- Disabling autonomy stops new routine dispatches; a plan already running is allowed to finish and one status line explains the pause.

## [0.199.0] - 2026-11-03

### Added

- Local speech recognition can use Parakeet V3, Nemotron 3.5 or GigaAM v3 beside the Whisper models. Each download is pinned to an upstream revision and checked by size and SHA-256 before it can be selected.
- Nemotron 3.5 shows a partial transcript in the HUD while you hold the push-to-talk key; only the final transcript is sent to the companion.

### Changed

- The speech model list shows each model's download size, languages, streaming or offline mode and licence, and refuses a language the selected model does not support instead of changing models silently.
- An interrupted download now leaves an installed model usable, and a corrupt or tampered model file is rejected before it is loaded.

## [0.198.0] - 2026-11-03

### Added

- The companion remembers what it saw inside containers, tells you where an item is, and can move items between containers in one call.

## [0.197.1] - 2026-11-03

### Changed

- `survey_area` now shows what the companion can actually see, with coordinates; a hidden block stays unseen.
- A search strategy that does not apply to a resource is refused before a task starts, and the refusal names the allowed strategies.
- A build request now receives planning guidance for shared materials and handing the owner their share.

### Fixed

- A stone search now reports the reason it stopped, keeps its search budget while a plan waits, and lets a failed step in a plan be replaced instead of clearing the whole plan.
- The companion can give an item it is holding, and its mining hints point to a search tool that can find a buried resource.

## [0.197.0] - 2026-11-03

### Added

- `excavate` mines a bounded box, tunnel, descending stair, shaft or strip mine in one call, with the same protection, support, drop, tool and inventory rules as ordinary mining.
- `mine_blocks` accepts `radius`, `exclude`, `until_item`/`until_count` and `require_tool`; `mine_block_at` accepts `vein`, `vein_limit` and `collect`; `fell_tree` accepts `structures`.

### Changed

- A tree search reuses its observation snapshot for a few ticks instead of rebuilding the cache every tick, and a long mining job no longer widens its evidence fetch with every refused block.

### Fixed

- A vein neighbour above lava or with a full inventory is now refused with its reason instead of losing its drop.
- A mining search centred on a point no longer gives up when the nearest match is protected, and a stale refusal no longer appears in a later summary.
- A felling no longer counts a log as cut when it was unloaded or replaced before it was reached, and it no longer takes or rescues an item the owner dropped at the tree.
- `find_trees` applies its radius to trunk evidence and lists the requested number of trees even when log structures are nearby.
- Mining tools name the arguments they accept instead of silently ignoring an unknown one.

## [0.196.0] - 2026-11-03

### Added

- Free time tells you what stopped an activity — a missing support block, one of its own places, or a tree it could not climb — and repeats the same blocker only once.
- Free time works inside the dig sites it registered itself; a remembered mine now covers the box it dug instead of the radius it searched.
- Every free-time shift and every direct line now appears in the durable log (`shift.start`, `shift.end`, `shift.report`, `assistant.direct`).

### Changed

- A build placed without coordinates stands on the ground instead of on a tree canopy.
- A tree whose sides cannot be climbed is cut as far as the ground reaches instead of being left standing.

### Fixed

- The generic "I couldn't finish my free-time activity" no longer hides the cause behind a repeated line.


## [0.195.1] - 2026-11-03

### Fixed

- A new destination the companion already stands in now ends navigation at once instead of walking the previous route to its end first, and a stopped route stays stopped.
- Walking to coordinates that are not finite numbers or lie outside the world height now fails immediately, instead of searching, gathering material and giving up.
- A portal trip fails fast when the companion cannot walk into the portal, checks its destination before it sets off, and walks into the frame instead of teleporting into it.
- A portal is looked for only in loaded chunks, so asking for a portal trip no longer generates the surrounding chunks on the server thread.
- A quiet walk, an explicit "follow me" and a wait keep their flags and remaining time across a restart, and an interrupted jump or portal trip is restored with its plan.

### Changed

- `stay` and `jump` now work for a trusted player in creative mode; `go_to`, `follow_player` and `travel_through_portal` stay owner-gated because they can dig, build or cross a dimension.

## [0.195.0] - 2026-11-03

### Changed

- A remembered resource site that a visit proves empty is forgotten, so the companion stops walking back to places it has already cleared instead of touring them site by site.

## [0.194.1] - 2026-11-03

### Fixed

- The game no longer crashes when a menu snapshot cannot be encoded: the companion menu closes with a warning in the log and the server keeps running.
- The settings screen opens and searches in every mode; a search that keeps only a category's buttons no longer fails to rebuild the screen.
- The companion says it is stuck and needs a decision when a goal is unfinished and its queue is idle, instead of standing still in silence.
- A crafting step that fails for a reason other than missing materials names the step, instead of reporting ingredients the companion already carries.
- A cancelled turn is written to the log once, not twice.

## [0.194.0] - 2026-11-03

### Changed

- A request for a crafted item is now planned from the finished item, so the acquisition planner works out the logs, planks, sticks and stone itself instead of the companion hand-counting an ingredient chain.
- A failed queue step now points at retrying it or replacing that step while keeping the rest of the plan, instead of cancelling the whole plan and starting over.
- A turn that recovers from a failed plan now receives the planning and repair guidance, and the standing working method tells the companion to prefer nearby wood and never to name a species the player did not ask for.

### Fixed

- The companion no longer starts a social line before it has heard the owner speak: it waits for the first owner message, learns the language from it, and delivers anything it noticed in the meantime only after that.
- A happening noticed while the owner is quiet, away or in danger is no longer marked as told before its line is actually spoken, so it is delivered once when the companion can speak instead of being replaced by a neutral question.
- The companion no longer fails a crafting step because it counted the ingredients for the finished tools by hand; the acquisition planner computes the chain from the live inventory after every step.

## [0.193.1] - 2026-11-03

### Fixed

- The game no longer crashes when the companion menu is open while the companion's log holds provider request or reply entries: the menu snapshot now carries those entries instead of failing to encode.

## [0.193.0] - 2026-11-03

### Added

- Structured logging: the server writes JSONL records with levels, categories, sequence ids and cause links under `logs/friendai/`, beside a readable Markdown digest, and the companion can search them with `logs_search` (owner only).
- A **Logs** settings category controls the detail level, categories, file sizes, retention and digests, and opens the folder from the screen; the Log tab has open-folder, copy-path and pause buttons.
- `/friendai logs path|level|prune|export` prints the folder, changes the level live, prunes old files and writes a diagnostic bundle.

### Changed

- `normal` writes metadata only; `detailed` adds prompt, reply and tool-result bodies after redaction, and `off` writes no files.

## [0.192.0] - 2026-11-03

### Changed

- The companion highlight now traces the body instead of drawing a box around it, and it starts switched off: turn it on with the new **Outline** switch in the companion menu's Settings tab, the **Display** settings, or the unbound **Companion outline** key.

## [0.191.0] - 2026-11-02

### Fixed

- Free-time planning keeps recent failure evidence, respects the need cooldown, and gives concise translated reports for newly encountered blockers without repeating the same recent failure or plan-blocker question within five minutes.
- Independent targetless actions are no longer treated as duplicate work across companions.
- Learning-only skill outcome turns can still use their permitted tools without narrating routine results; task cancellations remain in diagnostics without an unnecessary model turn.
- Language metadata is no longer offered as an ambient small-talk topic, and away summaries preserve translation keys and arguments until the owner returns.
- Planner guidance now shows the queue parser's condition shape and valid remembered-place semantics, reducing retries that discard intended guards.
- Nighttime autonomy now starts a shelter reflex when no local home is known; it builds when stocked, otherwise it lights the area and waits safely. Planner schemas no longer advertise a duplicate `local` search scope, and crafting docs clarify that `station` means a keep-or-take policy.

## [0.190.0] - 2026-11-02

### Added

- Streaming replies can speak their first guard-accepted sentence before the provider finishes; the complete reply remains authoritative and tool calls still wait for the whole response.
- A Voice setting can turn early streamed speech off and wait for the full reply. The first sentence is also withheld when safety cannot be decided.
- Early streamed speech now uses the full reply guard: coordinates, internal names, code fences, line breaks and unfinished numbers are held or reported incomplete instead of being spoken; a delivered prefix that the full reply later rejects shows one cut-off notice.

## [0.189.0] - 2026-11-02

### Added

- `travel_through_portal` walks into an existing lit nether portal and lets vanilla move the companion; a missing portal is a typed failure, never a direct dimension teleport.

## [0.188.0] - 2026-11-02

### Fixed

- An unknown local speech model id no longer silently loads Whisper `base`; recognition reports not-ready until a supported model is selected.

## [0.187.0] - 2026-11-02

### Changed

- Approaching a distant entity now uses the resource-journey legs and chunk leases, recreating the journey when the target moves, before the final local approach.

## [0.186.0] - 2026-11-02

### Changed

- Following an owner more than 64 blocks away now uses the resource-journey legs and chunk leases, recreating the journey when the owner moves beyond the leg corridor.

## [0.185.0] - 2026-11-02

### Changed

- A `go_to` target farther than 64 blocks uses the existing resource-journey legs and chunk leases instead of one local search, so a long walk crosses the loaded edge in bounded steps.

## [0.184.0] - 2026-11-02

### Changed

- A route is now trimmed by projecting the companion onto nearby legs, not only by an exact node match, so a walked leg is dropped without stepping back when the body is between grid nodes.

## [0.183.0] - 2026-11-02

### Added

- A replan for a structured plan tells the planner the pending action path, so a branch-aware proposal is prepared against the node it must repair.

## [0.182.0] - 2026-11-02

### Added

- `plan_patch` accepts a pending action path (`step 1 → then #1`) and converts it to a bounded plan route, so a branch or repeat body can be patched without hand-computing indices.

## [0.181.0] - 2026-11-02

### Added

- A plan blocked on a `tool_at_least` block now gets the smallest vanilla pickaxe from an explicit block-to-tool table, inserted once as an `obtain_item` prerequisite.

## [0.180.0] - 2026-11-02

### Added

- A replan proposal for an unstarted structured plan replaces its tree atomically through the plan patch path, and a proposal applied after the caller lost access is refused.

## [0.179.0] - 2026-11-02

### Added

- `plan_patch` applies a fingerprinted node-range patch to an unstarted structured plan, keeping its id and cursor; a started plan or a mismatched fingerprint is refused.

## [0.178.0] - 2026-11-02

### Added

- Plan fingerprints now cover the plan tree and cursor, and an unstarted structured plan can receive a bounded node-range patch behind its fingerprint; a started structured plan is refused.

## [0.177.0] - 2026-11-02

### Added

- `replan_plan` asks the planner to repair one stalled queued plan; the planner sees that plan, keeps its completed work, and patches its first pending flat step behind the fingerprint check.

## [0.176.0] - 2026-11-02

### Added

- A stalled plan can ask the planner for a repair through the new `Replan` event: the planner sees that plan instead of the primary goal, and the patch replaces its first pending step with the fingerprint check. Structured active frames remain refused.

## [0.175.0] - 2026-11-02

### Fixed

- `queue_edit replace` refuses to rewrite a step inside an active structured plan frame, so the interpreter cursor, branch choice and repeat counters cannot drift from the edited tree.

## [0.174.0] - 2026-11-02

### Added

- The companion menu has plan controls: pause, resume or defer the first queued plan; the server checks the target and the owner, and the global pause stays separate.

## [0.173.0] - 2026-11-02

### Changed

- The model is told that a missing guarded item is repaired once by the queue itself, so it states the requirement with `has_item` and does not duplicate the gathering work; `plan_help` explains the repair and its consent.

## [0.172.0] - 2026-11-02

### Added

- A planner proposal now carries the plan fingerprint it was prepared against; if that plan changed before the proposal is applied, the proposal is refused instead of replacing newer work.

## [0.171.0] - 2026-11-02

### Added

- A plan blocked on a missing guarded item gets one bounded `obtain_item` prerequisite inserted before the blocked step; the plan resumes when it finishes, and a repeated poll never enqueues the same remedy again.

## [0.170.0] - 2026-11-02

### Added

- `queue_show plan <id>` prints a short plan fingerprint and `queue_edit` accepts it as `expected`: an edit computed against older work is refused with a request to re-read the plan.

## [0.169.0] - 2026-11-02

### Added

- `plan_validate` now reports the declared prerequisites of the actions it would run (`smelt_items`, `brew_potion`, `place_block`), the evidence for each, and bounded proposed remedies, without changing the queue.

## [0.168.0] - 2026-11-02

### Added

- A stronghold search with an eye of ender spends one eye into a bounded compass hint; the eye guides the search but never reports the stronghold position as a find.

## [0.167.0] - 2026-11-02

### Added

- Two owners can agree on a bounded item handoff at a meeting point: both companions must be there, the source inventory is re-read, and the exact quantity moves once; a declined, interrupted or replayed offer moves nothing again.

## [0.166.0] - 2026-11-02

### Added

- A structure found by its marker blocks is remembered once as a landmark place, so a later structure search can travel to the verified instance instead of searching again.

## [0.165.0] - 2026-11-02

### Added

- `find_structure` and `search_structure` search for a village, pillager outpost, stronghold, nether fortress, bastion, ancient city or trial chamber through visible marker evidence; an unseen structure is never reported as found.

## [0.164.0] - 2026-11-02

### Added

- The companion menu has a **Map** tab: explored cells of the current dimension, remembered sites and walked roads, drawn from a bounded view rather than the full terrain record.

## [0.163.0] - 2026-11-02

### Added

- Owners can ask another owner's companion for one bounded, expiring piece of help, accept or decline it; an acceptance authorizes only the named help.

## [0.162.0] - 2026-11-02

### Added

- A streaming provider can deliver a reply as ordered sentences: the client plays them in order, never repeats one, and reports a cut-off answer once. **Stream replies** can be turned off in Voice settings to buffer the whole reply before speaking.

## [0.161.0] - 2026-11-02

### Added

- The companion can brew potions: `brew_potion` walks to a brewing stand, uses your water bottles, the recipe ingredient and blaze powder, keeps a half-finished stand resumable and reports the potion count and what it spent. `plan_brew` shows the same steps, operations and fuel without doing anything, and a missing bottle, ingredient, fuel or stand is one clear refusal.

## [0.160.0] - 2026-11-02

### Changed

- A multi-item request is now clearly one action: the companion's own tool descriptions say that mining, smelting, farming, storing, milking, picking up drops and clearing an area each cover the whole batch in one call, and a small floor points at the blueprint builder instead of one block at a time.

## [0.159.1] - 2026-11-02

### Fixed

- The companion no longer invents shared memories when it starts a conversation: its small talk is now a neutral question about your plans, preferences or work, and a fact you told it is repeated with the source named instead of being presented as something you did together.

## [0.159.0] - 2026-11-02

### Fixed

- Text the companion screens drew too close to its own background is readable again: the inventory's XP level, the `Y` in a task's coordinates and the grey "off" dot on a button now clear the WCAG contrast minimum, and a new test measures every colour pair the menu draws, including the surfaces a wash or a vanilla sprite puts behind it.

## [0.158.0] - 2026-11-02

### Added

- A goal can carry a deadline: set it in minutes with `set_goal` or `update_goal`, and the companion sees "due in N minutes" or "overdue by N minutes" before it plans. Old saved goals load unchanged with no deadline.

 - 2026-11-02

### Changed

- The subjects the companion has already raised, and what it learned about what you like talking about, now survive a server restart per owner instead of starting over.

 - 2026-11-02

### Added

- A remembered place or note now says how it was established — verified by a task, told by you, or inferred — and marks itself stale after a month, so the companion stops treating old guesses as current facts.
- A goal now carries a risk class worked out from the tools its work needs: the companion sees `risk: careful`, and `risk: destructive; ask owner first` before it plans anything that fights, clears an area or runs commands.

 - 2026-11-02

### Fixed

- A free-time shift the owner asked for no longer says the same thing twice when its plan fails: they get the specific reason once, not the reason plus a generic end report.

 - 2026-11-02

### Added

- A goal can now ask for outcomes the world can actually check beyond "have it in the bag": that the owner **received** the items, or that a named block stands at a position. Both are refused honestly when the world says no.
- Remembered places and notes now say how old they are in plain words (today, 3 days ago, over a month ago), so a stale memory reads as history instead of a promise.

 - 2026-11-02

### Changed

- Free time survives a restart: a shift keeps its purpose, budget and remaining time, and says one line when it ends — what it was for, what it got done and why it stopped. A shift whose plan did not come back ends as a work conflict instead of vanishing.
- After a failed attempt the companion no longer re-offers the remedy it already tried: the repeated-remedy check now matches the remedy wording it would actually use, so it moves to a different approach or names the blocker.

 - 2026-11-02

### Added

- The menu's activity line now shows what the running task is doing in one word (working, waiting).
- When a goal ends, the companion remembers one line about it that says whether the world confirmed it and the shortest fact a task actually verified — so an unproven "done" is remembered as unproven.

 - 2026-11-02

### Added

- The companion can now mention its shared history on its own — a recent achievement, the project you are on, a place it knows, the last thing a task verified, a remembered preference — at most three short items, only from facts it actually has, and only when they fit.

 - 2026-11-02

### Changed

- Free time now states what a shift is for, what it may spend and why it ended (owner back, owner spoke, budget spent, work conflict, done), and it refuses to start work that duplicates a queued job or an owner order.

 - 2026-11-02

### Added

- An **Interaction style** setting (Concise, Balanced, Expressive) that changes how much the companion says and narrates — never its permissions, facts, tools or safety rules. Default is Balanced.

 - 2026-11-02

### Added

- The companion menu now shows the active goal with its criteria and lets you **edit its wording** in place, so a goal set by chat can be corrected without starting over. Editing is owner-only and does not need operator rights.

 - 2026-11-02

### Fixed

- The companion can no longer report a goal as done when a criterion the world can check does not hold: such a claim is refused, the goal stays open, and the refusal names exactly what is still missing.

 - 2026-11-01

### Fixed

- The menu's **Retry** button no longer paints over **Pause** in the companion control tab; each button has its own slot again.
- The settings tab in the menu scrolls instead of drawing its lower switches over the Done button, settings switches announce which setting they belong to, and tab surfaces no longer cover their own widgets.

 - 2026-11-01

### Changed

- The settings screen now says exactly why voice will not start — a cloud voice without an API key, a local model that is not downloaded — using the same message the runtime prints instead of a generic "not configured", and it points at the model row when the chosen model cannot call tools.

## [0.146.0] - 2026-11-01

### Changed

- 46 more settings now explain themselves: each has a plain-language tooltip with its default, range and unit, whether it costs money, whether it touches the world or protection, and whether it applies when you press Save.

## [0.145.0] - 2026-11-01

### Security

- Text the companion remembers about what happened to you (a death, an advancement, a return) now goes through the same secret masking as the rest of the prompt, so a key that slipped into a name cannot reach the model through the journal.

## [0.144.0] - 2026-11-01

### Added

- A **Reset everything** button at the top of the first settings tab, next to the per-category buttons: it returns every setting of the screen to its defaults in one click, still without saving until you press Save. A single row keeps YACL's own per-option reset.

## [0.143.0] - 2026-11-01

### Changed

- The companion's face now answers the work itself: a finished job shows a short pleased expression and a failed one a displeased one, and both fade back on their own. Stopping a task on purpose changes nothing — danger and combat still win over both.

### Fixed

- CI's GameTest shard check listed eight registered test classes with no shard, so the gate failed before any test ran; every registered class is back in exactly one shard.

## [0.142.0] - 2026-11-01

### Added

- A **Reset this category** button at the top of every settings category: it puts that one category back to its defaults and leaves every other change alone. Nothing is saved until you press Save.

## [0.141.0] - 2026-11-01

### Added

- A **Retry** button in the companion menu: after a task failed or was stopped, one click queues the same job again, unchanged. It does nothing while the job is still running or queued.

## [0.140.0] - 2026-11-01

### Changed

- When the companion runs out of replans it now names the exact blocker — for example "target not reachable (can't reach 1 2 3)" — instead of reporting a generic failure, and it records no further lessons for that goal until you unblock it.

## [0.139.0] - 2026-11-01

### Changed

- When it plans new work, the companion is now told what its earlier tasks already proved (what it gathered, what changed), so a second plan stops re-doing steps it has already completed.

## [0.138.0] - 2026-11-01

### Changed

- After a task the companion now also reports how its health and hunger changed, so it notices when work cost it something and can say so or eat before the next job.

## [0.137.0] - 2026-11-01

### Added

- The companion can now drop a manner you dislike — teasing, humour, warmth, curiosity or energy — or reset the whole manner to neutral when you say how it talks is wrong. A dropped manner never drifts back on its own.

## [0.136.1] - 2026-11-01

### Fixed

- Memory compaction no longer fails when the companion is not present in the world; the merge still applies and the manner only drifts while the companion exists.

## [0.136.0] - 2026-11-01

### Changed

- Every settings category now says what it affects — `Client`, `Server` — so it is clear before you open it whether a change touches the world for everyone or only your screen.


<!-- Add entries here while you work; the version bump moves them into that version's section. -->

## [0.135.0] - 2026-11-01

### Changed

- The companion's own lines are calmer: about one every two minutes when you are free, never closer than a minute and a half, and longer pauses while it works, rests or you are away.

## [0.134.0] - 2026-11-01

### Changed

- The subjects the companion raises now follow what you answer: a subject you reply to twice comes up more often, one that drew silence less often and never twice in a row.
- Subjects about grief, money, health or contact details are never raised, in every interface language.

## [0.133.0] - 2026-11-01

### Added

- The companion's manner can drift a little with shared history: an applied memory compaction moves one of its five traits one small step, and the drift shows in how it says things, never in what it knows, what it may do or a safety rule. It is kept in the memory book and survives death and restarts.

## [0.132.0] - 2026-11-01

### Added

- An announced advancement and a return after half an hour now join the journal the companion may speak from; a quick reconnect is not treated as an absence. The advancement rides a one-line mixin because Fabric has no advancement event.

## [0.131.0] - 2026-11-01

### Added

- When a config file was damaged and the mod is running from the last good backup, the settings screen says so instead of leaving the situation invisible.

## [0.130.0] - 2026-11-01

### Added

- A **Pause / Resume** button in the companion menu's Control tab, the same switch as `/friendai pause`: the label follows the real state, so a held companion reads "Resume" even after a rejoin.

### Changed

- The Control tab lays its five buttons out by the width available instead of assuming four, so they still fit on the smallest menu.

## [0.129.0] - 2026-11-01

### Added

- `/friendai pause` holds the companion's work and `/friendai resume` lets it continue the same job from where it stopped. The hold survives a rejoin and a respawn until you release it, and a paused companion never reports work as finished.

## [0.128.0] - 2026-11-01

### Changed

- A finished task now tells the companion which plan and which goal it belonged to, so its next reply connects the result to the work it was meant to prove instead of reading as an unrelated event.

## [0.127.0] - 2026-11-01

### Added

- When nothing has happened worth a line, the companion may now open a topic of its own in the language you write in. It never repeats a topic it already raised, and a real happening always comes first.

## [0.126.0] - 2026-11-01

### Added

- The companion remembers what happened to you: a death, a respawn, a change of dimension and a return are kept in a small per-owner journal and the newest one may be said once, when you are near and free. An older memory file loads with an empty journal instead of being refused.

## [0.125.0] - 2026-11-01

### Added

- A **Feeling** tab in the companion menu shows the mood, the bond the owner has earned and its last reasons, plus the current goal with each criterion marked met or not proven. Only the owner sees it; guests and other players never receive it.

## [0.124.1] - 2026-11-01

### Changed

- The pace of the companion's own lines now follows the shipped conversation cadence: a per-situation gap with a little variation, a quiet window right after you speak, and a backoff when a line drew no reaction.

## [0.124.0] - 2026-11-01

### Added

- The settings screen has a **search** field that filters categories and options by name or synonym, and a **Basic / Advanced** switch so keys, budgets, radii and blacklists stay out of the way until you ask for them.
- Profiles can be created, duplicated, renamed and deleted from the screen, with the last profile and the one in use protected.
- Settings can be **exported** to a file with keys masked and **imported** back, refusing a file this build does not understand and never letting a masked key overwrite a real one.

## [0.123.0] - 2026-11-01

### Changed

- A finished job is now checked against the goal it was started for: criteria the world cannot show are reported back as **not proven yet**, so the companion stops calling unfinished work done.

## [0.122.0] - 2026-11-01

### Added

- The companion can speak first: when you are near, not fighting and not busy, it may say one line about something that happened — today, the death it remembers. That line is words only: no tools, no work started, no coordinates, and it is never repeated.
- **Chat → Let the companion speak first** switches it off (it then answers only), and `/friendai speak status` reports the state.

## [0.121.0] - 2026-11-01

### Added

- Gifts and rescues now count toward the bond: handing something over pays once per kind while the amount keeps growing, and killing the mob that just hurt you is remembered as a rescue. The daily cap still applies.

## [0.120.0] - 2026-11-01

### Added

- **Show my companion through walls**: a box appears around your own companion when it is more than 12 blocks away or hidden, with an unbound **Companion outline** key and a switch in a new **Display** tab. Another player's companion is never outlined.
- The companion now shows a mood that lasts: it turns worried only after a moment of real danger, stays worried a little longer, and reacts to a hit, to finished work and to what you explicitly say.
- A **bond built from deeds** — shared finished work, gifts, rescues, and the odd hit — kept in the memory book, surviving death and restarts, with `/friendai social status` to see the tier, the mood and the last reasons. The bond only changes tone; it never changes a permission.

## [0.119.0] - 2026-11-01

### Added

- The companion now drops everything it carries where it dies — bag, armour and both hands, once each — and goes back for it: an idle or following companion fetches drops within 24 blocks on its own, and with free time allowed it walks farther. A hazard (lava, fire, the void), a spot it cannot reach or a full bag is reported instead of retried forever.
- Two new owner tools: `recover_drops` sends it back for the last death's things, `dropped_items` reports what is still there. Saying "leave it" is remembered until the next death.

### Changed

- After a death the new body starts with an empty bag; hunger, experience, settings and queued work still carry over.

## [0.118.0] - 2026-11-01

### Added

- Consequential switches now explain themselves: digging and bridging on the way, hearing unaddressed chat, letting guests talk, building in free time and protecting valuable drops each carry a tooltip, as do the memory and skill limits.

### Changed

- `architecture/settings-inventory.md` records every server setting, its default, clamp, screen key and tooltip, so a new option has a checklist to fit into.

## [0.117.0] - 2026-11-01

### Added

- The settings screen now reaches the remaining server options: tree sight, blocked-queue notices and the free-time watchdog under **Tasks**; mine and place merging, prompt limits and planner limits under **World**; the path-search node budget; and the instruction-skill caps under **Companion**. Every one carries a tooltip with its default, range and unit.

## [0.116.0] - 2026-11-01

### Added

- The **Memory** tab controls how conversation lines are kept: how many, how long each may be, how many days they survive and when the companion is warned memory is nearly full, plus a switch for model-driven compaction.
- The **Free time** tab now covers working while you are offline, the offline shift rate and how quickly a paused shift resumes when you return.

## [0.115.0] - 2026-11-01

### Added

- The **Chat** tab now exposes the longest reply and the guest cooldown in seconds, and explains the hearing radius in a tooltip.
- The **Planning** tab now exposes the per-turn tool budget, how much chat history is sent, the model request timeout and the pause between replies.

## [0.114.0] - 2026-11-01

### Added

- **Trading** and **Resources** settings tabs expose villager trading radii, price and location freshness, wait limits and barter amounts, plus resource search and expedition radii and the escort distances used when the owner walks away — each with a plain-language tooltip.
- The **Companion** tab now shows chunk loading and its radius.

## [0.113.0] - 2026-11-01

### Added

- An **Autonomy** settings tab controls the companion's free time: whether it acts while you are idle or away, shift length, how many shifts it may take per hour, the cooldown after a failed shift, and whether it may touch saved places or build.

## [0.112.0] - 2026-11-01

### Added

- A **World** settings tab edits path-finding permissions and budgets, saved places and the nearby-mob guard for structures, with plain-language tooltips.

## [0.111.0] - 2026-11-01

### Added

- A **Tasks** settings tab edits follow-by-default, mining and tree search radii, task timeout, queue caps and drop collection, with plain-language tooltips.

## [0.110.0] - 2026-11-01

### Added

- A **Planning** settings tab edits tool routing, autonomy, replan limit, goal nudge interval, system-prompt budget and planner timeout, with plain-language tooltips.

## [0.109.1] - 2026-11-01

### Fixed

- Long translated labels in the companion menu no longer clip at the smallest GUI scale; the menu is now checked in all eight languages.

## [0.109.0] - 2026-11-01

### Changed

- The provider screen loads the model list automatically when it opens with a usable key, instead of waiting for **Refresh models**.

## [0.108.0] - 2026-11-01

### Changed

- The provider screen hides the custom base URL behind a collapsed **Advanced** group, so the common setup stays short.

## [0.107.1] - 2026-11-01

### Changed

- The provider model list now survives a restart, so a provider outage no longer empties the model picker after relaunching the game.

## [0.107.0] - 2026-11-01

### Added

- The provider screen now shows whether the selected service is ready, still needs an API key, still needs a model, or is a local endpoint.

## [0.106.0] - 2026-11-01

### Added

- Deepgram as a paid speech-recognition provider, with a key, a model and a language.

## [0.105.0] - 2026-11-01

### Added

- Google Cloud Speech-to-Text as a paid recognition provider, with a key and a language.

## [0.104.0] - 2026-11-01

### Added

- Google Cloud Text-to-Speech as a paid speech-synthesis provider, with a key, voice, language, speed and LINEAR16 playback.

## [0.103.1] - 2026-11-01

### Fixed

- The German and Spanish **Reset** buttons no longer clip at the smallest GUI scale.

## [0.103.0] - 2026-11-01

### Added

- `/friendai settings` prints the effective provider, model, autonomy, chunk loading, hearing radius, memory and instruction-skill settings for a dedicated server without opening the client screen.

## [0.102.0] - 2026-11-01

### Added

- The provider screen now has a **Get an API key** button that opens the selected service's key page.

## [0.101.0] - 2026-11-01

### Added

- German, French, Spanish, Brazilian Portuguese, Simplified Chinese and Ukrainian interface translations, with placeholder parity enforced for every language.
- Portuguese is now recognised by the language detector, so an owner writing Portuguese gets Portuguese replies.
- The README is now a landing page with a feature table, contents, badges and language switcher, and is translated into Russian, Ukrainian, German, French, Spanish, Brazilian Portuguese and Simplified Chinese.

## [0.100.0] - 2026-11-01

### Changed

- Provider model lists are cached for a day and keep the last successful list when a provider is offline, so opening the provider screen no longer discards models on a failed refresh.

## [0.99.0] - 2026-11-01

### Added

- The companion's body language now shows above its head: focus while it works, worry when hurt or in danger, pleasure after a finished job, displeasure after a failed one, and alarm in combat.

## [0.98.0] - 2026-11-01

### Added

- Named LLM presets for OpenRouter, DeepSeek, Groq, Mistral, xAI, Together AI, Fireworks AI, Cerebras and GitHub Models, all using the existing OpenAI-compatible protocol; `openai_compat` remains the escape hatch.

## [0.97.0] - 2026-11-01

### Added

- The operator Log tab now has request and reply entries for each model step: the system/message previews and offered tools on the way out, and the reply text, tool calls, finish reason and usage on the way back.

## [0.96.4] - 2026-11-01

### Fixed

- The planner is now told that a standing tree is one `fell_tree` step, not a `mine_blocks` count, so “collect 32 jungle logs” no longer starts a per-log mining plan.

## [0.96.3] - 2026-11-01

### Fixed

- A companion can now climb a water column taller than eight blocks: a rising stroke no longer counts as a submerged lateral swim and exhausts the breath budget.

## [0.96.2] - 2026-11-01

### Fixed

- A companion no longer breaks a block that has lava directly below it: the break is refused with the cell and a remedy, so neither the drop nor the companion falls into the lava.

## [0.96.1] - 2026-11-01

### Fixed

- A task that is alive but stops making progress now stops with “no progress for N s: …” instead of burning the whole five-minute timeout, and a short soak checks that a long runner session finishes or cancels without a duplicate terminal event.

## [0.96.0] - 2026-11-01

### Added

- The companion now understands the exact orders “follow me”, “stay”, “come here”, “stop”, “status” and “inventory” in English and Russian even when the language model is unavailable, and runs them through the same tools and access checks as before; `/friendai status` says when only these local orders work.

## [0.95.12] - 2026-11-01

### Fixed

- A guarding companion no longer starts fights with neutral mobs or the warden: endermen, piglins and zombified piglins are attacked only when provoked, a piglin group is avoided unless ordered, and the warden and dragon are treated as dangers rather than targets.

## [0.95.11] - 2026-11-01

### Added

- `/friendai diagnose` writes a bounded, redacted diagnostic bundle for the owner (or an operator for a named owner), with an optional `chat` history and never an API key.

## [0.95.10] - 2026-11-01

### Fixed

- A house asked for with a planks, slab or full-block roof now gets the matching stairs instead of failing with an unknown block state, and a roof with no stairs variant is refused before the first block with a message that names the field and the fix.

## [0.95.9] - 2026-11-01

### Fixed

- A companion that broke the block it was standing on no longer calls the thing it was sent for unreachable. Standing on the rim of the hole it has just dug, with nothing under its own feet, it now steps back onto solid ground and carries on instead of refusing every step it could take.

## [0.95.8] - 2026-11-01

### Fixed

- A companion that drops into the hole it has just dug keeps working instead of giving up: while it is falling there is nothing under its feet to stand and reach from, and it used to call the block it was sent for unreachable. It now waits until it lands and mines on from there.

## [0.95.7] - 2026-11-01

### Fixed

- A companion on a busy server looks at what is around it right now instead of standing blind: the view sweep no longer queues a fresh pass behind the one still running, so the sights it acts on stay current and a block its own digging exposes is noticed at once instead of being lost behind minutes-old checks.

## [0.95.6] - 2026-11-01

### Fixed

- A companion digging for a buried resource on a busy server now sees the faces its own digging opens. With several companions around, a dig's sighting could be dropped behind a full queue of view checks, so the search gave up with "no minecraft:stone observed or remembered nearby" while standing in the stone it had just mined.
- A companion asked for leather no longer answers that cows have none. It learns what creatures drop from sixteen samples instead of five, so one unlucky run of empty loot rolls can no longer hide a real source.

## [0.95.5] - 2026-10-31

### Fixed

- A companion that mined a few blocks down now places its crafting table or furnace on the rim of the hole it dug instead of giving up with "no free spot nearby", so it can craft what it went down for.

## [0.95.4] - 2026-10-31

### Fixed

- The companion notices the stone its own digging uncovers: restarting the view sweep from a new spot no longer throws away the block changes the dig had just queued, so a buried resource it exposes becomes known instead of being searched for again.

## [0.95.3] - 2026-10-31

### Fixed

- The companion reaches a mob or a player it was sent to instead of standing a step short and giving up: the last stretch of the walk is finished by hand when the route ends just outside the reach.
- The companion notices a block its own digging exposes: a sighting queued before it moved is re-aimed from where it stands instead of being dropped.

## [0.95.2] - 2026-10-31

### Fixed

- The companion finishes a tall build instead of giving up partway: when it has scaffolded itself above a block it still has to place, it takes its own column back down and places the block instead of failing the whole build.

## [0.95.1] - 2026-10-31

### Fixed

- A tall tree is felled completely and every log is picked up: the companion finishes its climb standing on the scaffold, not in mid-jump, so the top logs are no longer left behind, and it walks the last step onto a drop its route stopped just short of.
- A campfire that has gone out no longer counts as a cooking station: the companion checks the live block instead of the memory of it.

## [0.95.0] - 2026-10-30

### Changed

- The Tasks tab shows each task's arguments as readable chips instead of raw JSON: the block or item with its icon and name, the coordinates as X Y Z, and the count. Item ids in task results and history are shown by their game names, and tool names read as plain words.
- The Overview tab's Activity card is laid out as labelled rows (free time, next step, budget, last result, planner model) with item icons and game names instead of one block of text.
- The Toggles tab is now Settings and sits at the bottom of the menu list, below Debug. Each switch is a card with a title, a short description, the reason when it cannot be changed, and a clear On/Off switch.
- Opening the companion menu no longer pauses the companion: it keeps working while you look at its tabs.

### Fixed

- The movement overlay no longer switches itself on when the settings page opens: it is off at the start of every connection and is no longer stored in the client config.

## [0.94.0] - 2026-10-30

### Added

- The companion can now look back at itself: `read_log` shows its own recent activity (owner only), `recent_chat` returns the last messages of a conversation including its own replies, `memory_overview` lists every fact with its id and how full each memory book is, and `compress_memory` merges duplicate or superseded facts, as a dry run first and applied only when the owner agrees. Promises are never merged and no fact is dropped without a replacement.
- Conversations are kept per owner in a transcript that survives restarts and death. A trusted player can read only their own conversation and a guest none; secrets are masked when it is written and when it is read.
- The Memory tab has a "Recent chat" entry that shows the last lines and a "Clear chat" button with a confirming second click.
- `memory.transcriptMaxEntries`, `memory.transcriptMaxTextChars`, `memory.transcriptRetentionDays`, `memory.compactAtPercent` and `memory.compactionEnabled` in the server config (schema 19; an older file is upgraded with a backup).

### Changed

- `recall` can be narrowed by a text fragment and a category, and says what it searched when nothing matches instead of claiming nothing is remembered.
- The memory block of the prompt shows how full each facts book is, and a short "your own records" note tells the model when to read its log, conversations and memory.

### Fixed

- The Memory tab refreshes only when what it shows has changed, including for a player with a custom description.

## [0.93.1] - 2026-10-30

### Fixed

- A companion no longer spends its last building block on a single rise it cannot climb: when a stair or bridge needs more blocks than it carries, it gathers them first or gives the job up instead of leaving a stump in the way.
- A companion boxed in with no way out now reports that the target is unreachable instead of crashing the walk while it looks for building material.

## [0.93.0] - 2026-10-30

### Added

- Mining a valuable block whose drop would fall into lava, fire, a hole or the void now builds a catch block under it first, takes the drop, and then removes the block again. Ore next to a lava pool no longer burns and ore over a ravine no longer strands.
- `mining.protectDrops`, `mining.valuableBlocks` and `mining.catchBlocks` in the server config and a Mining category in the settings screen.

### Changed

- An ore whose drop has nowhere safe to land and no catch block can be built there is left in place with an answer that names where the drop would go and what is missing, instead of being mined and lost.
- The debug overlay marks the catch cells before the block is broken, and the mining summary says how many catch blocks were placed and removed.

### Fixed

- Stopping a mining job no longer leaves its catch blocks or route pillars standing in the world; they are taken down like a cancelled build's scaffold.

## [0.92.0] - 2026-10-30

### Added

- The companion can read its own instruction catalogue: `list_skills` shows the id, title, source, version, on/off state and a one-line description of every skill it knows, one page at a time.
- `skill_help` returns the skill-authoring checklist with the real limits, so the rules are available even on a turn where the Writing skills procedure was not selected.
- A new built-in skill, Writing skills, teaches the companion to turn a finished goal or a failed shift into one reusable procedure instead of losing the lesson.
- Nine more built-in skills now advise on planning after a failure, routes and terrain, mining and the drops, self-care, exploration, combat, storage and crafting, trust and privacy, and repairing mistakes. Trust and privacy is public, so a guest also receives it.
- Built-in skill titles follow one naming rule, so adding a catalogue entry is a data file plus two titles.

## [0.91.1] - 2026-10-30

### Fixed

- A running companion no longer skids past the planned route: it slows down before a corner and before the end of the route, so it stays on the path instead of swinging wide and doubling back.
- A companion that arrives at the edge of a gap off the line of the jump keeps lining up first, so it no longer takes off sideways and falls into the pit.

## [0.91.0] - 2026-10-30

### Added

- Pointing at an ore or a log now mines the whole connected vein (up to 32 blocks) instead of stopping at the one block. Every block is checked for tools and protection as before, and the answer says how many were mined.

### Fixed

- A pointed mine reports what it actually picked up. When the drop is still on the ground the answer gives its place and suggests picking it up, instead of claiming the block dropped nothing.
- A drop that fell into the hole the mine just dug is picked up from the rim of the hole instead of being left behind as unreachable.
- A pointed mine with a full inventory refuses before breaking the block, so the drop is not left lying on the ground.
- Answers like "no coal nearby" now say that nothing was seen or remembered within the radius and name the tools that look around, instead of reading like a fact about the whole world.

## [0.90.1] - 2026-10-30

### Fixed

- A tree, block or place search starts around the companion itself. Asking for wood no longer sends it to the tree nearest to you, and the job still starts while you are far away or offline.

## [0.90.0] - 2026-10-30

### Changed

- The companion jumps like a player: it leaps up onto a ledge one block higher across a gap of up to two blocks, and down onto lower ground across a gap of up to four blocks, a longer crossing the further it falls.
- A companion too hungry to sprint now hops a one-block gap with a walking jump instead of walking around it; wider gaps still need a running start.

### Fixed

- The companion holds its speed through a leap, so it no longer drops short of a wide gap or the edge of a ledge.

## [0.89.2] - 2026-10-30

### Fixed

- A companion carried past the middle of a block by its own momentum on a climb or a diagonal step now counts the step as done instead of turning back to the middle, so it no longer steps back a block before going on.

## [0.89.1] - 2026-10-30

### Changed

- Route planning is lighter: the path search and the terrain cache it reads no longer box every block position, so long routes cost less per tick, and the companion sorts out what you ask of it a little faster.

## [0.89.0] - 2026-10-30

### Added

- The companion spends its own survival items: it pours a water bucket to break a fall and takes the source back, drinks milk to clear a poison or a slow that costs the job, eats a golden apple or drinks a healing potion when it is critical outside a fight, drinks fire resistance in lava and water breathing under water, and throws a splash potion at a wounded owner standing next to it.

### Fixed

- Clearing an area no longer stands still on leaves the companion cannot reach: it works from the nearest cells outward, which opens up the inside of a thick canopy, and it stops with a report after three unreachable cells in a row instead of searching for a route to each of them.
- A tree felled from a log high on the trunk now loses every log down to its foot: the companion follows the trunk from what it saw instead of stopping at the part it could see.
- A log cut above the leaves is no longer lost: the companion breaks the leaf the drop rests on so it falls where it can be picked up.

## [0.88.0] - 2026-10-30

### Added

- The companion leaps a whole ravine: a running jump now clears a gap of one, two or three empty blocks instead of a single missing block.

### Fixed

- The companion runs up to a gap and leaps it instead of walking off the edge and falling in; without the food to sprint it walks around the gap or bridges it.

## [0.87.0] - 2026-10-30

### Added

- Survival building places blocks at a player's pace: `tasks.placeIntervalTicks` (default 4 ticks, range 1–40, server config schema 17) instead of one per server tick; creative mode keeps one block per tick.
- The companion holds the block it is placing and swings once per placement instead of working with an empty hand.
