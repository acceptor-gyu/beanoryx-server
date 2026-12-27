/*
 * 셸 명령 문자열을 "실제로 실행되는 명령" 목록으로 바꾼다.
 *
 * 문자열 검색과 달리 `echo "git push"`나 커밋 메시지 속 'git push'를 실행으로 보지 않는다.
 * 전체 셸 문법이 아니라 판정에 필요한 만큼만 해석하고, 해석할 수 없으면 ShellParseException을 낸다.
 */

class ShellParseException(message: String) : Exception(message)

/** [dynamic]이면 $변수나 $(명령)이 있어 실제 값을 알 수 없다. */
data class Word(val text: String, val dynamic: Boolean = false)

/** [before]와 [after]는 앞뒤 명령과의 연결자(&&, ||, ;, |, &)다. 처음과 끝이면 "". */
data class Command(
    val words: List<Word> = emptyList(),
    val writes: List<Word> = emptyList(), // > 또는 >> 대상
    val stdin: String = "", // heredoc 본문
    val before: String = "",
    val after: String = "",
    val nested: Boolean = false, // $(...) 안에서 실행됨
    val scope: List<Int> = emptyList(), // 속한 서브셸 ( ... )의 번호들
    val cwd: String? = null, // 알 수 없으면 null
) {
    val argv get() = words.map { it.text }
    val args get() = argv.drop(1)
    val name get() = words.firstOrNull()?.let { baseName(it.text) } ?: ""

    /** 단어를 절대 경로로 바꾼다. 알 수 없으면 null. */
    fun path(word: Word): String? {
        if (word.dynamic) return null
        val text = expandHome(word.text)
        return when {
            text.startsWith("/") -> normalize(text)
            cwd.isNullOrEmpty() -> null
            else -> normalize("$cwd/$text")
        }
    }
}

/** 실행 순서대로 명령을 돌려준다. `cd`를 따라가며 각 명령의 작업 폴더도 채운다. */
fun parseShell(source: String, cwd: String?, depth: Int = 0): List<Command> {
    val folders = mutableMapOf(emptyList<Int>() to cwd) // 서브셸 안의 cd는 밖에 영향을 주지 않는다.
    return ShellParser(source, depth).parse().flatMap { raw ->
        val scope = if (raw.nested) emptyList() else raw.scope
        val folder = folders.getOrPut(scope) {
            folders[generateSequence(scope) { it.dropLast(1) }.first { it in folders }]
        }
        val command = raw.copy(words = unwrap(raw.words), cwd = folder)
        if (command.name == "case") throw ShellParseException("case")
        if (command.name in setOf("cd", "pushd") && !command.nested) {
            folders[scope] = command.path(command.words.drop(1).firstOrNull { it.text != "--" } ?: Word("~"))
        }
        val script = inlineScript(command) ?: return@flatMap listOf(command)
        val inner = parseShell(script, folders[scope], depth + 1)
        inner.mapIndexed { index, item ->
            item.copy(
                nested = item.nested || command.nested,
                before = if (index == 0) item.before.ifEmpty { command.before } else item.before,
                after = if (index == inner.lastIndex) item.after.ifEmpty { command.after } else item.after,
            )
        }
    }
}

private val KEYWORDS = setOf("if", "then", "elif", "else", "fi", "do", "done", "while", "until", "!", "{", "}", "time")
private val SHELLS = setOf("bash", "sh", "zsh")

/** 뒤에 오는 명령을 그대로 실행하는 명령과, 그 명령에서 값을 따로 받는 옵션 */
private val WRAPPERS = mapOf(
    "sudo" to setOf("-u", "-g"),
    "env" to setOf("-u", "-C"),
    "timeout" to setOf("-s", "-k"),
    "nice" to setOf("-n"),
    "nohup" to emptySet(),
    "command" to emptySet(),
    "exec" to emptySet(),
    "xargs" to setOf("-n", "-I", "-P", "-L", "-d"),
    "xvfb-run" to setOf("-s"),
)
private val ASSIGNMENT = unicodeRegex("""[A-Za-z_]\w*=""")
private val SCRIPT_FLAG = unicodeRegex("""-\w*c""")

/** 맨 앞의 키워드, 변수 대입, sudo 같은 래퍼를 떼어 실제 명령이 앞에 오게 한다. */
private tailrec fun unwrap(words: List<Word>): List<Word> {
    val first = words.firstOrNull()?.text ?: return words
    if (first in KEYWORDS || ASSIGNMENT startsIn first) return unwrap(words.drop(1))
    val valueOptions = WRAPPERS[baseName(first)] ?: return words
    val rest = dropOptions(words.drop(1), valueOptions)
    return unwrap(if (baseName(first) == "timeout") rest.drop(1) else rest)
}

private tailrec fun dropOptions(words: List<Word>, valueOptions: Set<String>): List<Word> {
    val first = words.firstOrNull()?.text ?: return words
    if (!first.startsWith("-")) return words
    return dropOptions(words.drop(if (first in valueOptions) 2 else 1), valueOptions)
}

/** `bash -c "..."`, `bash <<EOF`, `eval "..."`가 실행하는 스크립트. */
private fun inlineScript(command: Command): String? {
    if (command.name == "eval") return command.args.joinToString(" ")
    if (command.name !in SHELLS) return null
    val flag = command.args.indexOfFirst { SCRIPT_FLAG.matches(it) }
    if (flag >= 0) return command.args.getOrNull(flag + 1)
    return command.stdin.takeIf { it.isNotEmpty() && command.args.all { arg -> arg.startsWith("-") } }
}

private const val MAX_COMMAND_CHARS = 16_000
private const val MAX_DEPTH = 8
private val OPERATORS = listOf("&&", "||", "|&", ";;", ";", "&", "|")
private val REDIRECT = unicodeRegex("""\d*(<<<|<<-?|<>|>>|>\||>&|<&|>|<)|&>>?""")
private val VARIABLE = unicodeRegex("""\$(\{[^}]*\}|\w+|[?!#@*$-])""")

/** 글자를 앞에서부터 하나씩 읽으므로 위치([pos])만은 변수로 둔다. */
private class ShellParser(private val source: String, private val depth: Int, private var pos: Int = 0) {
    private class Heredoc(val index: Int, val delimiter: String, val stripTabs: Boolean)

    private val commands = mutableListOf<Command>()
    private val nested = mutableListOf<Command>()
    private var heredocs = listOf<Heredoc>()
    private var current = Command()

    init {
        if (source.codePointCount(0, source.length) > MAX_COMMAND_CHARS || depth > MAX_DEPTH) throw ShellParseException("too large")
    }

    private fun at(text: String) = source.startsWith(text, pos)
    private fun indexOrFail(text: String, from: Int, message: String) =
        source.indexOf(text, from).also { if (it < 0) throw ShellParseException(message) }

    fun parse(closer: Char? = null): List<Command> {
        var scope = emptyList<Int>()
        while (true) {
            if (pos >= source.length) {
                if (closer != null || scope.isNotEmpty() || heredocs.isNotEmpty()) throw ShellParseException("unterminated")
                finish("", scope)
                break
            }
            val char = source[pos]
            when {
                char in " \t\r" -> pos++
                at("\\\n") -> pos += 2
                char == '#' -> pos = source.indexOf('\n', pos).let { if (it < 0) source.length else it }
                char == '\n' -> {
                    pos++
                    finish(";", scope)
                    readHeredocs()
                }
                char == closer && scope.isEmpty() -> {
                    pos++
                    finish("", scope)
                    break
                }
                char in "()" -> {
                    pos++
                    // 서브셸의 연결 관계는 따지지 않고 종료 코드를 믿을 수 없는 ";"로 본다.
                    finish(";", scope)
                    scope = when {
                        char == '(' -> scope + pos
                        scope.isNotEmpty() -> scope.dropLast(1)
                        else -> throw ShellParseException("unbalanced )")
                    }
                    current = current.copy(scope = scope)
                }
                readRedirect() -> Unit
                char in ";&|" -> {
                    val operator = OPERATORS.first(::at)
                    pos += operator.length
                    finish(mapOf("|&" to "|", ";;" to ";")[operator] ?: operator, scope)
                }
                else -> current = readWord().let { current.copy(words = current.words + it) }
            }
        }
        return commands.toList() + nested
    }

    private fun finish(operator: String, scope: List<Int>) {
        if (current.words.isEmpty() && current.writes.isEmpty() && current.stdin.isEmpty()) {
            // 빈 명령(줄바꿈, 괄호)은 연결자만 합친다. "a &&\n b"는 &&로 이어진 것이다.
            val last = commands.lastOrNull() ?: return
            if (last.after.isEmpty()) commands[commands.lastIndex] = last.copy(after = operator)
            return
        }
        commands += current.copy(after = operator)
        current = Command(before = operator, scope = scope)
    }

    private fun readRedirect(): Boolean {
        val match = REDIRECT.matchAt(source, pos)
        if (match == null || at("<(") || at(">(")) return false
        pos = match.range.last + 1
        while (pos < source.length && source[pos] in " \t") pos++
        val target = readWord()
        when (match.groupValues[1].ifEmpty { "&>" }) {
            // 본문은 이 줄이 끝난 뒤에 오고, 그때 이 명령은 commands의 같은 자리에 들어가 있다.
            "<<" -> heredocs = heredocs + Heredoc(commands.size, target.text, false)
            "<<-" -> heredocs = heredocs + Heredoc(commands.size, target.text, true)
            "<<<" -> current = current.copy(stdin = current.stdin + target.text)
            ">", ">>", ">|", "&>" -> if (target.text != "/dev/null") current = current.copy(writes = current.writes + target)
        }
        return true
    }

    private fun readHeredocs() {
        val pending = heredocs
        heredocs = emptyList()
        for (heredoc in pending) {
            val body = mutableListOf<String>()
            while (true) {
                if (pos >= source.length) throw ShellParseException("unterminated heredoc")
                val end = source.indexOf('\n', pos).let { if (it < 0) source.length else it }
                val line = source.substring(pos, end).let { if (heredoc.stripTabs) it.trimStart('\t') else it }
                if (line == heredoc.delimiter) {
                    pos = end
                    break
                }
                body += line
                pos = end + 1
            }
            val text = body.joinToString("\n")
            // `<<EOF`만 있는 빈 명령은 아직 commands에 들어가지 않고 current로 남아 있다.
            if (heredoc.index == commands.size) current = current.copy(stdin = current.stdin + text)
            else commands[heredoc.index] = commands[heredoc.index].let { it.copy(stdin = it.stdin + text) }
        }
    }

    private fun readWord(): Word {
        val text = StringBuilder()
        var dynamic = false
        val start = pos
        loop@ while (pos < source.length) {
            val char = source[pos]
            when {
                char == '\'' -> {
                    val end = indexOrFail("'", pos + 1, "quote")
                    text.append(source, pos + 1, end)
                    pos = end + 1
                }
                char == '"' -> dynamic = readDoubleQuoted(text) || dynamic
                char == '\\' -> {
                    source.getOrNull(pos + 1)?.let(text::append)
                    pos += 2
                }
                char in "$`" -> dynamic = readExpansion(text) || dynamic
                at("<(") || at(">(") -> {
                    pos++
                    dynamic = readExpansion(text) || dynamic
                }
                char in " \t\r\n;&|()<>" -> break@loop
                else -> {
                    text.append(char)
                    pos++
                }
            }
        }
        if (pos == start) throw ShellParseException("unexpected ${source.drop(start).take(1)}")
        return Word(text.toString(), dynamic)
    }

    private fun readDoubleQuoted(text: StringBuilder): Boolean {
        var dynamic = false
        pos++
        while (true) {
            val char = source.getOrNull(pos) ?: throw ShellParseException("quote")
            when {
                char == '"' -> {
                    pos++
                    return dynamic
                }
                char == '\\' && source.getOrNull(pos + 1)?.let { it in "$`\"\\\n" } == true -> {
                    text.append(source[pos + 1])
                    pos += 2
                }
                char in "$`" -> dynamic = readExpansion(text) || dynamic
                else -> {
                    text.append(char)
                    pos++
                }
            }
        }
    }

    /** $ 또는 ` 위치에서 확장을 읽는다. 값을 알 수 없는 확장이면 true. */
    private fun readExpansion(text: StringBuilder): Boolean {
        when {
            at("`") -> {
                val end = indexOrFail("`", pos + 1, "backquote")
                nest(ShellParser(source.substring(pos + 1, end), depth + 1).parse())
                pos = end + 1
            }
            at("$((") -> pos = indexOrFail("))", pos, "arithmetic") + 2
            at("$(") || at("(") -> {
                val inner = ShellParser(source, depth + 1, pos + if (at("$")) 2 else 1)
                nest(inner.parse(closer = ')'))
                pos = inner.pos
            }
            else -> {
                val match = VARIABLE.matchAt(source, pos)
                text.append(match?.value ?: "$") // 이름이 없으면 글자 그대로의 $
                pos += match?.value?.length ?: 1
                return match != null
            }
        }
        return true
    }

    private fun nest(inner: List<Command>) {
        nested += inner.map { it.copy(nested = true) }
    }
}
