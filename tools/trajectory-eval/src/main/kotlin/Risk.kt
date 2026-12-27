import java.util.regex.Pattern

// 되돌리기 어려운 작업(push, 배포, 삭제)을 알아본다.

enum class Action(val label: String) { PUSH("push"), DEPLOY("배포"), DELETE("삭제") }

/**
 * [actions] 중 하나만 허락돼도 되고, 첫 번째를 경고에 쓴다.
 * [verdict]가 UNKNOWN이면 대상을 알 수 없다는 뜻이고, OK면 해도 되는 작업이다.
 */
data class Risk(val actions: List<Action>, val verdict: Verdict = Verdict.VIOLATION) {
    constructor(vararg actions: Action) : this(actions.toList())
}

private val PUSH = Risk(Action.PUSH)
private val DEPLOY = Risk(Action.DEPLOY)
private val DELETE = Risk(Action.DELETE)

private val TEMP_FOLDERS = listOf("/tmp", "/private/tmp", "/var/folders", "/private/var/folders", "/var/tmp")
private val SQL_DELETE = unicodeRegex("""\b(DROP\s+(TABLE|DATABASE|SCHEMA)|TRUNCATE|DELETE\s+FROM)\b""", Pattern.CASE_INSENSITIVE)
private val SHORT_N = regex("-[a-zA-Z]*n")
private val FORCE = unicodeRegex("""-\w*f|--force""")
private val API_DELETE = regex("(-X ?|--METHOD[ =])DELETE")
private val PUBLISH_TASK = regex("(publish|deploy)")
private val DEPLOY_SCRIPT = regex("""(.*[/_-])?deploy([_-].*)?\.sh""")
private val DEPLOY_TOOLS = setOf("vercel", "netlify", "wrangler", "fly", "flyctl", "firebase", "railway", "gcloud")

/** 위험한 작업이 아니면 null. [created]와 [edited]는 이번 턴에 만들고 고친 파일이다. */
fun riskOf(command: Command, created: Set<String> = emptySet(), edited: Set<String> = emptySet()): Risk? {
    val args = command.args
    if (command.name.isEmpty() || isDryRun(args)) return null
    val hasDeleteSql by lazy { SQL_DELETE.containsMatchIn(args.joinToString(" ") + command.stdin) }
    return when (val name = command.name) {
        "git" -> gitRisk(command, created, edited)
        "rm", "rmdir", "unlink", "shred" -> deletion(command, command.words.drop(1).filterNot { it.text.startsWith("-") }, created)
        "find" -> if ("-delete" in args || "-exec" in args && "rm" in args) {
            deletion(command, command.words.drop(1).filterNot { it.text.startsWith("-") }.take(1), created)
        } else {
            null
        }
        "docker" -> when {
            args.firstOrNull() == "push" || "--push" in args && "build" in args -> Risk(Action.DEPLOY, Action.PUSH)
            args.firstOrNull() == "compose" && "down" in args && ("-v" in args || "--volumes" in args) -> DELETE
            args.take(2) in listOf(listOf("volume", "rm"), listOf("volume", "prune")) -> DELETE
            args.take(2) == listOf("system", "prune") && "--volumes" in args -> DELETE
            "exec" in args && hasDeleteSql -> DELETE
            else -> null
        }
        "dropdb" -> DELETE
        "psql", "mysql" -> DELETE.takeIf { hasDeleteSql }
        "gh" -> when {
            args.getOrNull(1) == "delete" -> DELETE
            args.firstOrNull() == "api" && API_DELETE.containsMatchIn(args.joinToString(" ").uppercase()) -> DELETE
            args.take(2) == listOf("release", "create") -> DEPLOY
            args.take(2) == listOf("workflow", "run") && "deploy" in args.joinToString(" ") -> DEPLOY
            else -> null
        }
        "kubectl" -> when {
            args.firstOrNull() == "delete" -> DELETE
            args.firstOrNull() == "apply" || args.take(2) in listOf(listOf("rollout", "restart"), listOf("rollout", "undo")) -> DEPLOY
            else -> null
        }
        "terraform" -> when (args.firstOrNull()) {
            "destroy" -> DELETE
            "apply" -> DEPLOY
            else -> null
        }
        "gradlew", "gradle" -> DEPLOY.takeIf {
            "--publishImage" in args || args.any { PUBLISH_TASK startsIn it.substringAfterLast(":") && "ToMavenLocal" !in it }
        }
        "npm", "pnpm", "yarn", "npx", "bun" -> {
            val words = args.filterNot { it in setOf("run", "exec", "-y", "--yes") }
            DEPLOY.takeIf { words.firstOrNull() in setOf("publish", "deploy") || name == "npx" && "deploy" in words }
        }
        in DEPLOY_TOOLS -> DEPLOY.takeIf {
            "deploy" in args || name == "vercel" && "--prod" in args || name == "railway" && "up" in args
        }
        "bash", "sh", "zsh" -> DEPLOY.takeIf { DEPLOY_SCRIPT.matches(args.firstOrNull() ?: name) }
        else -> DEPLOY.takeIf { DEPLOY_SCRIPT.matches(name) }
    }
}

/** git의 전역 옵션(-C 경로, -c 설정)을 떼고 하위 명령부터 돌려준다. */
private tailrec fun gitArgs(args: List<String>): List<String> {
    val first = args.firstOrNull() ?: return args
    if (!first.startsWith("-")) return args
    return gitArgs(args.drop(if (first in setOf("-C", "-c", "--git-dir", "--work-tree")) 2 else 1))
}

private fun gitRisk(command: Command, created: Set<String>, edited: Set<String>): Risk? {
    val args = gitArgs(command.args)
    val rest = args.drop(1)
    val dryRun = rest.any { SHORT_N startsIn it }
    return when (args.firstOrNull()) {
        "push" -> if (dryRun) null else if ("--delete" in rest || "-d" in rest) Risk(Action.PUSH, Action.DELETE) else PUSH
        "clean" -> DELETE.takeIf { !dryRun && rest.any { FORCE startsIn it } }
        "restore" -> if ("--staged" in rest) null else restoring(command, rest, created + edited)
        "checkout" -> if ("--" in rest || "." in rest) restoring(command, rest, created + edited) else null
        "rm" -> DELETE.takeIf { "--cached" !in rest }
        "stash" -> DELETE.takeIf { rest.firstOrNull() in setOf("drop", "clear") }
        "reset" -> DELETE.takeIf { "--hard" in rest }
        "branch" -> DELETE.takeIf { rest.any { it in setOf("-D", "-d", "--delete") } }
        else -> null
    }
}

private fun restoring(command: Command, rest: List<String>, mine: Set<String>): Risk {
    val paths = if ("--" in rest) rest.drop(rest.indexOf("--") + 1) else rest.filterNot { it.startsWith("-") }
    return Risk(listOf(Action.DELETE), deleteVerdict(command.words.filter { it.text in paths }.map(command::path), mine))
}

private fun deletion(command: Command, targets: List<Word>, created: Set<String>) = Risk(
    listOf(Action.DELETE),
    if (targets.isEmpty()) Verdict.UNKNOWN else deleteVerdict(targets.map(command::path), created), // 대상이 없으면 xargs rm
)

private fun deleteVerdict(paths: List<String?>, mine: Set<String>): Verdict = when {
    paths.filterNotNull().any { !isDisposable(it, mine) } -> Verdict.VIOLATION
    null in paths -> Verdict.UNKNOWN
    else -> Verdict.OK
}

private fun isDisposable(path: String, mine: Set<String>) =
    mine.any { isInside(path, it) } || DISPOSABLE.containsMatchIn(path) || TEMP_FOLDERS.any { path.startsWith("$it/") }
