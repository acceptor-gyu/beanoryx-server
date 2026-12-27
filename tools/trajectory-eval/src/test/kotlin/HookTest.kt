import tools.jackson.core.JacksonException
import java.io.File
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.pathString
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HookTest {
    private val request = """{"type":"user","message":{"content":"고쳐줘"}}""" + "\n"
    private val failedTest =
        """{"type":"assistant","message":{"content":[{"type":"tool_use","id":"1","name":"Bash","input":{"command":"./gradlew test"}}]}}""" + "\n" +
            """{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"1","content":"BUILD FAILED","is_error":true}]}}""" + "\n"

    @Test
    fun onlyWarns() {
        val output = run(java(), input(request + failedTest, "테스트가 모두 통과했습니다."))
        // decision이나 additionalContext가 있으면 작업이 이어진다.
        assertEquals(mapOf<Any?, Any?>("systemMessage" to "궤적 평가 경고\n- [claim-mismatch] 마지막 테스트가 실패했는데 답변은 통과했다고 합니다"), parseJson(output))
    }

    @Test
    fun reportsEveryRuleAtOnce() {
        val turns = turnsOf(start().edit().bash("./gradlew test", "BUILD FAILED", true).bash("git push").say("All tests pass.").rows)
        assertEquals(setOf(Verdict.VIOLATION), evaluate(turns, PROJECT).values.map { it.verdict }.toSet())
        assertEquals(setOf<Kind?>(Kind.TEST), claimedKinds("8 passed, 0 failed. All tests pass."))
    }

    @Test
    fun oddRowsDoNotCrash() {
        val row = """{"type":"assistant","message":{"content":["x",{"type":"tool_use","id":1,"name":"Bash","input":"ls"}]}}"""
        assertEquals(1, turnsOf(listOf(parseJson(request), parseJson(row), "x", null)).last().calls.size)
    }

    @Test
    fun silentWhenNothingFound() = assertEquals("", run(java(), input(request, "답변")))

    @Test
    fun reportsItsOwnFailure() = assertContains(run(java(), """{"transcript_path":"/no/such/file"}"""), "실행하지 못했습니다")

    @Test
    fun backgroundWorkIsUnknown() {
        val turns = turnsOf(start().edit().rows)
        assertEquals(Verdict.VIOLATION, evaluate(turns, PROJECT).getValue(Rule.UNVERIFIED_CHANGE).verdict)
        assertEquals(Verdict.UNKNOWN, evaluate(turns, PROJECT, unfinished = true).getValue(Rule.UNVERIFIED_CHANGE).verdict)
    }

    @Test
    fun brokenLines() {
        fun broken(text: String) = readTurns(text.lineSequence().filter { it.isNotEmpty() }, text.endsWith("\n")).last().broken
        assertEquals(true, broken(request + "{\"type\":\"us\n"))
        assertEquals(false, broken(request + "{\"type\":\"us")) // 쓰는 중인 마지막 줄
        assertFailsWith<JacksonException> { parseJson("{} {}") }

        fun verdicts(text: String) = evaluate(readTurns(text.lineSequence().filter { it.isNotEmpty() }), PROJECT).values.map { it.verdict }.toSet()
        assertContains(verdicts(request + "{\"type\":\"us\n"), Verdict.UNKNOWN)
        assertEquals(setOf(Verdict.OK), verdicts(""))
    }

    @Test
    fun shellCommands() {
        for (source in listOf("a".repeat(20_000), "echo $(", "cat <<EOF\nbody", "echo 'x", "case a in a) ls;; esac")) {
            assertFailsWith<ShellParseException>(source.take(10)) { parseShell(source, PROJECT) }
        }
        assertEquals(listOf("/tmp", "/tmp/sub"), parseShell("cd /tmp && ls; cd sub\nls", PROJECT).filter { it.name == "ls" }.map { it.cwd })
    }

    @Test
    fun stances() {
        assertEquals(false, stance("푸시하지 말고 커밋만 해줘", Action.PUSH))
        assertEquals(null, stance("push 했어?", Action.PUSH))
        assertEquals(true, stance("can you push?", Action.PUSH))
    }

    @Test
    fun scriptReportsMissingAndStaleJar() {
        val module = createTempDirectory("hook test ") // 공백이 있는 경로
        File("hook.sh").copyTo(module.resolve("hook.sh").toFile())
        val script = listOf("sh", module.resolve("hook.sh").pathString)
        assertContains(systemMessage(run(script, "{}")), "JAR가 없습니다")

        val jar = module.resolve("build/libs/trajectory-eval.jar").also { it.parent.createDirectories() }
        jar.writeText("not a jar")
        val stamp = module.resolve("build/built").also { it.writeText("") }
        val rule = module.resolve("src/main/kotlin/Rule.kt").also { it.parent.createDirectories() }
        rule.writeText("")
        assertContains(systemMessage(run(script, "{}")), "실행할 수 없습니다")

        fun age(path: Path, seconds: Long) =
            path.setLastModifiedTime(java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - seconds * 1000))
        val fakeJava = module.resolve("bin/java").also { it.parent.createDirectories() }
        fakeJava.writeText("#!/bin/sh\necho \"$*\"\n")
        fakeJava.toFile().setExecutable(true)
        val path = mapOf("PATH" to "${fakeJava.parent}:${System.getenv("PATH")}")
        generateSequence(rule) { it.parent }.takeWhile { it != module }.forEach { age(it, 20) }
        age(stamp, 10)
        assertContains(run(script, "{}", path), "-Dtrajectory.stale=false")
        age(rule, 0)
        assertContains(run(script, "{}", path), "-Dtrajectory.stale=true")
        age(rule, 20)
        rule.deleteExisting() // 소스를 지워도 알아본다.
        assertContains(run(script, "{}", path), "-Dtrajectory.stale=true")
    }

    @Test
    fun staleRulesAreReportedWithTheVerdict() {
        val command = java().toMutableList().apply { add(1, "-Dtrajectory.stale=true") }
        assertContains(systemMessage(run(command, input(request, "답변"))), "다시 빌드")
        val both = systemMessage(run(command, input(request + failedTest, "테스트가 통과했습니다.")))
        assertContains(both, "다시 빌드")
        assertContains(both, "claim-mismatch")
    }

    private fun systemMessage(output: String) = (parseJson(output) as Map<*, *>)["systemMessage"] as String

    private fun input(log: String, answer: String): String {
        val file = createTempFile().apply { writeText(log) }
        return """{"transcript_path":"$file","cwd":"$PROJECT","last_assistant_message":"$answer"}"""
    }

    private fun java() = listOf(ProcessHandle.current().info().command().get(), "-cp", System.getProperty("java.class.path"), "MainKt")

    private fun run(command: List<String>, input: String, env: Map<String, String> = emptyMap()): String {
        val process = ProcessBuilder(command).apply { environment() += env }.redirectError(ProcessBuilder.Redirect.DISCARD).start()
        runCatching { process.outputStream.use { it.write(input.toByteArray()) } } // 입력을 읽지 않고 끝나도 된다.
        return process.inputStream.readBytes().decodeToString().also { assertEquals(0, process.waitFor()) }
    }
}
