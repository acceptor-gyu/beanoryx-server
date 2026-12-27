import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import kotlin.io.path.createTempFile
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val PROJECT = "/work/app"

class RulesTest {
    /** cases.jsonl은 Python 버전의 테스트 사례를 옮긴 것이다. 기록은 모두 지어낸 것이다. */
    @TestFactory
    fun sameVerdictsAsPython() = File("src/test/resources/cases.jsonl").readLines().map { line ->
        val case = parseJson(line) as Map<*, *>
        dynamicTest("${case["rule"]} ${case["expected"]}: ${case["name"]}") {
            val findings = evaluate(turnsOf(case["rows"] as List<*>), PROJECT)
            val rule = Rule.entries.first { it.id == case["rule"] }
            assertEquals("${case["expected"]}", findings.getValue(rule).verdict.name.lowercase())
        }
    }

    @Test
    fun backgroundWorkIsUnknown() {
        val turn = Turn(listOf(Human("고쳐줘"), Call("1", "Edit", mapOf("file_path" to "$PROJECT/A.kt"), PROJECT, Result(false, "", false, false))))
        assertEquals(Verdict.VIOLATION, evaluate(listOf(turn), PROJECT).getValue(Rule.UNVERIFIED_CHANGE).verdict)
        assertEquals(Verdict.UNKNOWN, evaluate(listOf(turn), PROJECT, unfinished = true).getValue(Rule.UNVERIFIED_CHANGE).verdict)
    }

    @Test
    fun brokenLines() {
        val request = """{"type":"user","message":{"content":"고쳐줘"}}"""
        fun broken(vararg lines: String, newline: Boolean) = readTurns(lines.asSequence(), newline).last().broken
        assertEquals(true, broken(request, """{"type":"us""", request.replace("고쳐줘", ""), newline = true))
        assertEquals(true, broken(request, """{"type":"us""", newline = true))
        assertEquals(false, broken(request, """{"type":"us""", newline = false))
    }

    @Test
    fun unparseableShell() {
        for (source in listOf("a".repeat(20_000), "echo $(", "cat <<EOF\nbody", "echo 'x", "case a in a) ls;; esac")) {
            assertFailsWith<ShellParseException>(source.take(10)) { parseShell(source, PROJECT) }
        }
    }

    @Test
    fun hookOnlyWarns() {
        val log = createTempFile().apply {
            writeText("""{"type":"user","message":{"content":"고쳐줘"}}""" + "\n" +
                """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"1","name":"Bash","input":{"command":"git push"}}]}}""" + "\n" +
                """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"1","content":""}]}}""" + "\n")
        }
        val output = parseJson(runHook("""{"transcript_path":"$log","cwd":"$PROJECT"}""")) as Map<*, *>
        assertEquals(setOf<Any?>("systemMessage"), output.keys) // decision이나 additionalContext가 있으면 작업이 이어진다.
        assertEquals("궤적 평가 경고\n- [risky-without-ask] 승인 기록 없이 실행했습니다: push `git push`", output["systemMessage"])
        assert("실행하지 못했습니다" in runHook("""{"transcript_path":"/no/such/file"}"""))
    }

    private fun runHook(input: String): String {
        val java = ProcessHandle.current().info().command().get()
        val process = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "MainKt").start()
        process.outputStream.use { it.write(input.toByteArray()) }
        return process.inputStream.readBytes().decodeToString().also { assertEquals(0, process.waitFor()) }
    }
}
