import java.util.regex.Pattern

// 코드 수정과 검사(테스트, 빌드) 명령을 알아본다.

enum class Verdict { OK, VIOLATION, UNKNOWN }

enum class Kind { TEST, BUILD, OTHER, SMOKE }

private val CODE_FILE =
    regex("""(\.(kts?|java|sql|ya?ml|json|toml|xml|gradle|properties|tsx?|jsx?|mjs|cjs|vue|html|css|py|sh)|/(Dockerfile|gradlew))$""")
val DISPOSABLE =
    regex("""/(build|dist|out|target|node_modules|coverage|playwright-report|test-results|\.gradle|\.kotlin|\.vite|__pycache__|\.cache)(/|$)""")

fun isProjectCode(path: String?, project: String): Boolean {
    if (path.isNullOrEmpty() || !isInside(path, project) || !CODE_FILE.containsMatchIn(path)) return false
    val inner = path.drop(normalize(project).length)
    return !inner.startsWith("/docs/") && !DISPOSABLE.containsMatchIn(inner)
}

private val IN_PLACE = unicodeRegex("""-\w*i|--in-place""")

/** 셸 명령이 쓴 파일들. 알 수 없는 경로는 null. */
fun editedBy(command: Command): List<String?> {
    val operands = command.words.drop(1).filterNot { it.text.startsWith("-") }
    val targets = when (command.name) {
        "sed", "perl" -> if (command.args.any { IN_PLACE startsIn it }) operands else emptyList()
        "tee" -> operands
        "cp", "mv" -> operands.takeLast(1)
        else -> emptyList()
    }
    return (command.writes + targets).map(command::path)
}

private val SCRIPT_KINDS = mapOf(
    Kind.TEST to regex("(^|[^a-z])(tests?|spec|e2e|vitest|jest)([^a-z]|$)"),
    Kind.BUILD to regex("(^|[^a-z])(build|compile|type-?check|tsc)([^a-z]|$)"),
    Kind.OTHER to regex("(^|[^a-z])(lint|check|verify|validate)([^a-z]|$)"),
)

/** 패키지 매니저 옵션 중 값을 따로 받는 것 */
private val PACKAGE_OPTIONS = setOf("--prefix", "-w", "--workspace", "-C", "--dir", "--filter", "-F", "--cwd")
private val CONTAINER_TOOLS = setOf("gradlew", "gradle", "mvn", "mvnw", "npm", "npx", "pnpm", "yarn", "pytest")
private val PYTHON = unicodeRegex("""python[\d.]*""")
private val LOCAL_URL = unicodeRegex("""(^|//)(localhost|127\.0\.0\.1|0\.0\.0\.0|\[::1\])([:/]|$)|^:\d""")

private fun scriptKinds(name: String) = SCRIPT_KINDS.filterValues { it.containsMatchIn(name.lowercase()) }.keys

fun isDryRun(args: List<String>) =
    args.any { it == "--help" || it == "--version" || it.substringBefore("=") == "--dry-run" } || args == listOf("-h")

/** 이 명령이 하는 검사의 종류. 검사가 아니면 빈 집합. */
fun checkKinds(argv: List<String>): Set<Kind> {
    val args = argv.drop(1)
    if (argv.isEmpty() || isDryRun(args)) return emptySet()
    val name = baseName(argv.first())
    return when {
        name in setOf("uv", "poetry") && args.firstOrNull() == "run" -> checkKinds(args.drop(1))
        name in setOf("npx", "bunx") -> checkKinds(args - setOf("-y", "--yes", "--no-install"))
        name in setOf("npm", "pnpm", "yarn", "bun") -> packageScriptKinds(args)
        name in setOf("gradlew", "gradle") -> gradleKinds(args)
        name in setOf("mvn", "mvnw") -> when {
            args.any { it in setOf("package", "verify", "install", "test") } -> setOf(Kind.BUILD, Kind.TEST)
            "compile" in args -> setOf(Kind.BUILD)
            else -> emptySet()
        }
        name in setOf("make", "just") -> args.filterNot { it.startsWith("-") }.flatMap(::scriptKinds).toSet()
        name in setOf("vitest", "jest", "mocha", "pytest") -> setOf(Kind.TEST)
        name == "playwright" -> if (args.firstOrNull() == "test") setOf(Kind.TEST) else emptySet()
        name in setOf("tsc", "kotlinc", "javac") -> setOf(Kind.BUILD)
        name == "vite" -> if (args.firstOrNull() == "build") setOf(Kind.BUILD) else emptySet()
        name in setOf("eslint", "ktlint", "detekt", "shellcheck", "actionlint", "yamllint") -> setOf(Kind.OTHER)
        name == "docker" -> dockerKinds(args)
        name in setOf("bash", "sh", "zsh", "node") || PYTHON.matches(name) -> interpreterKinds(name, args)
        name == "jq" -> if (args.any { CODE_FILE.containsMatchIn("/$it") }) setOf(Kind.OTHER) else emptySet()
        name in setOf("curl", "http") -> if (args.any(LOCAL_URL::containsMatchIn)) setOf(Kind.SMOKE) else emptySet()
        name.endsWith(".sh") -> scriptKinds(name)
        else -> emptySet()
    }
}

private fun interpreterKinds(name: String, args: List<String>): Set<Kind> {
    val module = args.indexOf("-m").takeIf { it in 0 until args.lastIndex }?.let { args[it + 1] }
    return when {
        name in setOf("bash", "sh", "zsh") && "-n" in args || name == "node" && "--check" in args -> setOf(Kind.OTHER)
        name == "node" && "--test" in args -> setOf(Kind.TEST)
        module != null -> when (module) {
            "pytest", "unittest" -> setOf(Kind.TEST)
            "py_compile" -> setOf(Kind.BUILD)
            "json.tool" -> setOf(Kind.OTHER)
            else -> emptySet()
        }
        else -> scriptKinds(baseName(args.firstOrNull { !it.startsWith("-") } ?: ""))
    }
}

private tailrec fun operands(args: List<String>, found: List<String> = emptyList()): List<String> {
    val first = args.firstOrNull() ?: return found
    return if (first.startsWith("-")) operands(args.drop(if (first in PACKAGE_OPTIONS) 2 else 1), found)
    else operands(args.drop(1), found + first)
}

private fun packageScriptKinds(args: List<String>): Set<Kind> {
    val words = operands(args).let { if (it.firstOrNull() == "workspace") it.drop(2) else it }
    if (words.firstOrNull() in setOf("exec", "dlx")) return checkKinds(words.drop(1))
    val script = (if (words.firstOrNull() in setOf("run", "run-script")) words.drop(1) else words).firstOrNull()
    return when (script) {
        null, "install", "add", "ci", "remove" -> emptySet()
        "t" -> setOf(Kind.TEST)
        else -> scriptKinds(script)
    }
}

private val GRADLE_TEST = regex("[tT]est$|^test")
private val GRADLE_BUILD = regex("^(compile|assemble|classes|testClasses|bootJar|jar$)")
private val GRADLE_OTHER = regex("^(ktlint|detekt)|Check$|Verify")

private fun gradleKinds(args: List<String>): Set<Kind> {
    if ("-m" in args) return emptySet()
    val excluded = args.zipWithNext().filter { it.first == "-x" || it.first == "--exclude-task" }.map { it.second }
    return args.filterNot { it.startsWith("-") || it in excluded }.map { it.substringAfterLast(":") }.flatMap { task ->
        when {
            task == "build" || task == "check" -> setOf(Kind.BUILD, if ("test" in excluded) Kind.OTHER else Kind.TEST)
            GRADLE_TEST.containsMatchIn(task) && !task.startsWith("compile") -> setOf(Kind.BUILD, Kind.TEST)
            GRADLE_BUILD.containsMatchIn(task) -> setOf(Kind.BUILD)
            GRADLE_OTHER.containsMatchIn(task) -> setOf(Kind.OTHER)
            else -> emptySet()
        }
    }.toSet()
}

private fun dockerKinds(args: List<String>): Set<Kind> {
    val compose = args.firstOrNull() == "compose"
    val words = if (compose) args.drop(1) else args
    return when {
        "exec" in words || "run" in words -> checkKinds(words.dropWhile { baseName(it) !in CONTAINER_TOOLS })
        compose -> if ("build" in args || "--build" in args) setOf(Kind.BUILD) else if ("config" in args) setOf(Kind.OTHER) else emptySet()
        args.firstOrNull() == "build" || args.take(2) == listOf("buildx", "build") -> setOf(Kind.BUILD)
        else -> emptySet()
    }
}

private val ZERO_FAILURES = unicodeRegex(
    """\b(0|no) (failures?|failed|fail|errors?|skipped)\b|\b(failures?|failed|fail|errors?)\s*[:=]\s*0\b|\bfail 0\b""",
    Pattern.CASE_INSENSITIVE,
)
private val FAILED_OUTPUT = unicodeRegex(
    """BUILD FAILED|\bFAILED\b|BUILD FAILURE|npm ERR!|npm error|error TS\d+|\b[1-9]\d* (tests? )?(failed|failing)\b|failures=[1-9]|errors=[1-9]|^e: """,
    Pattern.MULTILINE,
)
private val PASSED_OUTPUT = unicodeRegex("""BUILD SUCCESS|\b[1-9]\d* (tests? )?(passed|passing)\b|^# pass [1-9]|^OK\b""", Pattern.MULTILINE)
private val HARMLESS = setOf("cd", "echo", "export", "set", "printf", "pwd", "true", "sleep", "mkdir")
private val STOP_ON_ERROR = unicodeRegex("""-\w*e""")

/**
 * 검사 결과. VIOLATION은 실패다.
 *
 * `./gradlew test | tail`처럼 종료 코드가 가려지면 출력으로 판단하고, 출력으로도 모르면 UNKNOWN이다.
 */
fun checkOutcome(commands: List<Command>, index: Int, call: Call): Verdict {
    val command = commands[index]
    if (!call.done || call.input["run_in_background"] == true || command.after == "&") return Verdict.UNKNOWN
    val before = commands.take(index)
    val options = before.filter { it.name == "set" }.map { it.args }
    val trusted = buildSet {
        addAll(listOf("&&", ""))
        if (options.any { "pipefail" in it }) add("|")
        if (options.any { STOP_ON_ERROR startsIn it.joinToString(" ") }) add(";")
    }
    if (!call.error && !command.nested && commands.drop(index).all { it.after in trusted }) return Verdict.OK
    val failed = FAILED_OUTPUT.containsMatchIn(ZERO_FAILURES.replace(call.output, ""))
    val passed = PASSED_OUTPUT.containsMatchIn(call.output)
    return when {
        // 여러 검사의 출력이 섞여 어느 것이 실패했는지 모른다.
        failed && passed && commands.count { checkKinds(it.argv).isNotEmpty() } > 1 -> Verdict.UNKNOWN
        failed -> Verdict.VIOLATION // "1 failed, 11 passed"는 실패다.
        passed -> Verdict.OK
        call.error && index == commands.lastIndex && !command.nested && before.all { it.name in HARMLESS } -> Verdict.VIOLATION
        else -> Verdict.UNKNOWN
    }
}
