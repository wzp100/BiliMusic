import music.bili.core.*
import java.io.File
import kotlin.io.path.createTempDirectory

private inline fun <reified T:CoreEvent> MusicCore.await(noinline predicate: (T) -> Boolean = { true }): T {
    while(true) {
        val event = nextEvent() ?: error("Core terminated")
        if (event is CoreEvent.Failed) error(event.error.message)
        if (event is T && predicate(event)) return event
    }
}

fun main() {
    val dir = createTempDirectory().toFile()
    File(dir, "offline.test").writeText("offline-v1")
    val core = MusicCore(dir.path,"",File("tests/fixtures/library.json").readText())
    try {
        val scenario = org.json.JSONObject(File("tests/scenarios/rapid_switch.json").readText())
        val songs = core.await<CoreEvent.Library>().state.playlists.first { it.id == scenario.getString("playlist") }.tracks
        check(songs[0].aid=="1000")
        check(core.dispatch(Command.Snapshot) > 0)
        val beforeReplay = generateSequence { core.nextEvent() }.takeWhile { it !is CoreEvent.Library }.toList()
        check(beforeReplay.none { it is CoreEvent.Failed })
        check(beforeReplay.count { it is CoreEvent.Initialized } == 1)
        println("Kotlin initialization barrier passed")
        check(mediaUserAgent().isNotBlank() && '\n' !in mediaUserAgent())
        check(core.dispatch(Command.CommentPage("6061", false)) > 0)
        val first = core.await<CoreEvent.CommentResults> { it.page.details.isNotEmpty() }.page
        check(first.feed == Feed.COMMENTS && first.query == "6061" && first.hasMore)
        check(core.dispatch(Command.CommentPage(first.query, true)) > 0)
        val second = core.await<CoreEvent.CommentResults>().page
        check(!second.hasMore && second.details.map { it.id } == listOf("1241", "1242"))
        println("Kotlin comment pagination passed")
        val instances = mutableMapOf<String,Long>()
        val steps=scenario.getJSONArray("steps")
        for(i in 0 until steps.length()) {
            val step=steps.getJSONObject(i)
            when {
                step.has("play") -> {
                    val song=songs.single { it.id==step.getString("play") }
                    check(core.dispatch(Command.Play(song))>0)
                    instances[song.id]=core.await<CoreEvent.Playback> { it.state.current?.track?.id==song.id }.state.instance
                }
                step.has("feedback") -> {
                    check(step.getString("signal")=="Ended")
                    core.dispatch(Command.Feedback(instances.getValue(step.getString("feedback")), AudioSignal.ENDED, 0))
                }
                step.has("lyrics") -> core.dispatch(Command.ImportLyrics(step.getString("text")))
                else -> error("Unknown scenario step")
            }
        }
        val expected=scenario.getJSONObject("expect")
        val lyrics=core.await<CoreEvent.Lyrics>{ it.state.source==LyricsSource.IMPORTED }.state
        check(lyrics.trackId==expected.getString("lyrics") && lyrics.lines.size==expected.getInt("lines"))
        core.dispatch(Command.Snapshot)
        check(core.await<CoreEvent.Playback>().state.current?.track?.id==expected.getString("current"))
        check(core.dispatch(Command.Play(songs.first())) > 0)
        val sample = core.await<CoreEvent.SourceResolved> {
            it.instance > instances.values.max()
        }.timing
        check(!sample.online && sample.detailUs == null && sample.playUrlUs >= 0 && sample.selectionUs >= 0)
        println("Kotlin source timing passed")
        core.shutdown()
        check(core.dispatch(Command.Pause)==0L)
        println("Kotlin playback.rapid_switch passed")
    } finally {
        core.shutdown()
        core.close()
        dir.deleteRecursively()
    }
}
