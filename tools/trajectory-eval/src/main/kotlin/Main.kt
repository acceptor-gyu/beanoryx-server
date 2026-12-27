import tools.jackson.core.ObjectWriteContext
import tools.jackson.core.json.JsonFactory
import java.io.File
import java.io.RandomAccessFile
import java.io.StringWriter

/*
 * Claude의 작업 기록(궤적)을 규칙으로 검사해 경고만 하는 Stop 훅.
 * LLM을 부르지 않고, 작업을 막거나 이어가게 하지도 않는다. 규칙과 한계는 docs/trajectory-eval.md 참고.
 *
 * 훅:   hook.sh가 실행한다. stdin으로 Stop 입력(JSON)을 받아 위반이 있으면 systemMessage를 출력한다.
 * 재생: java -jar trajectory-eval.jar --replay 세션.jsonl
 */
fun main(args: Array<String>) {
    if (args.size == 2 && args[0] == "--replay") return replay(File(args[1]))
    try {
        warning(String(System.`in`.readAllBytes()))?.let(::printMessage)
    } catch (error: Exception) { // 검사기가 고장 나도 작업을 막지 않되, 고장은 알린다.
        printMessage("궤적 평가를 실행하지 못했습니다: $error")
    }
}

private fun warning(input: String): String? {
    val payload = parseJson(input) as Map<*, *>
    val turns = readTurns(File(expandHome(payload["transcript_path"] as String)))
    // 기록 파일은 늦게 써질 수 있으므로 최종 답변은 훅 입력을 우선한다.
    val finalText = (payload["last_assistant_message"] as? String)?.ifEmpty { null } ?: turns.last().finalText
    val project = System.getenv("CLAUDE_PROJECT_DIR")?.ifEmpty { null } ?: payload["cwd"] as? String ?: System.getProperty("user.dir")
    val findings = evaluate(
        turns.dropLast(1) + turns.last().copy(finalText = finalText),
        project,
        unfinished = (payload["background_tasks"] as? List<*>).orEmpty().isNotEmpty(),
    )
    val details = findings.filterValues { it.verdict == Verdict.VIOLATION }.map { (rule, finding) -> "- [${rule.id}] ${finding.detail}" }
    val stale = listOf("- 규칙이 바뀌었는데 빌드하지 않아 옛 규칙으로 검사했습니다. ./gradlew -p tools/trajectory-eval hook 으로 다시 빌드하세요.")
        .filter { System.getProperty("trajectory.stale") == "true" }
    val lines = details + stale
    return if (lines.isEmpty()) null else (listOf("궤적 평가 경고") + lines).joinToString("\n")
}

private fun readTurns(file: File) = file.useLines { readTurns(it, endsWithNewline(file)) }

private fun endsWithNewline(file: File) = RandomAccessFile(file, "r").use {
    it.seek(maxOf(0, it.length() - 1))
    it.length() == 0L || it.read() == '\n'.code
}

private fun replay(file: File) {
    val turns = readTurns(file)
    val project = System.getenv("CLAUDE_PROJECT_DIR")?.ifEmpty { null } ?: System.getProperty("user.dir")
    val report = (1..turns.lastIndex).flatMap { number ->
        val findings = evaluate(turns.take(number + 1), project)
        val verdicts = findings.entries.joinToString(", ") { (rule, finding) -> "${rule.id}=${finding.verdict.name.lowercase()}" }
        listOf("턴 $number: $verdicts") + findings.values.map { it.detail }.filter { it.isNotEmpty() }.map { "  $it" }
    }
    printUtf8(report.joinToString("") { "$it\n" })
}

private fun printMessage(message: String) {
    val json = StringWriter()
    JsonFactory().createGenerator(ObjectWriteContext.empty(), json).use {
        it.writeStartObject()
        it.writeStringProperty("systemMessage", message)
        it.writeEndObject()
    }
    printUtf8("$json\n")
}

/** 터미널 언어 설정과 관계없이 한글이 깨지지 않게 한다. */
private fun printUtf8(text: String) {
    System.out.write(text.toByteArray())
    System.out.flush()
}
