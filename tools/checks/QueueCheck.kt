import com.storyanalyser.data.ai.*
import com.storyanalyser.data.reading.ModelPool
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Offline JVM integration check against a disposable bridge in --demo mode. */
fun main(args: Array<String>) = runBlocking {
    val key = DeepSeek.pair(args[0])
    check(runCatching { DeepSeek.pair(args[0]) }.isFailure)
    val pc = AiEndpoint("pc",AiProvider.DEEPSEEK_WEB,"PC",DeepSeek.PC,key,DeepSeek.MODEL)
    val config = AiConfig(enabled=true,endpoints=listOf(pc),activeId=pc.id)
    check(ModelPool.of(config).width == 1)
    fun ask(ep: AiEndpoint, q: String) = AiClient.chat(ep,listOf(ChatMessage("user",q)),0f)
    val overlapping = (1..3).map { i-> async { ask(pc,"request $i").toList() } }.awaitAll()
    val ids = overlapping.map { result ->
        val end = result.last() as AiChunk.Archive
        val text = result.filterIsInstance<AiChunk.Text>().joinToString("") { it.text }
        check(end.state=="filtered")
        check(text=="The original reply is still here.\n\n    Indentation and emoji survive. 🐋")
        check(DeepSeek.read(pc,end.id).text == text)
        end.id
    }
    check(ids.distinct().size==3 && DeepSeek.list(pc).size==3)
    println("PASS three overlapping requests through PC bridge, three unique archives, exact text")
}
