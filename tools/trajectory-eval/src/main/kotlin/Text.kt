import java.util.regex.Pattern

/** `.`와 `$`가 \n만 줄 끝으로 보는 정규식. \w와 \b는 ASCII 기준이라 "PR을"에서도 \b가 동작한다. */
fun regex(pattern: String, vararg options: RegexOption) = Regex(pattern, options.toSet() + RegexOption.UNIX_LINES)

/** \w와 \b가 한글도 글자로 보는 정규식. */
fun unicodeRegex(pattern: String, flags: Int = 0) =
    Pattern.compile(pattern, flags or Pattern.UNIX_LINES or Pattern.UNICODE_CHARACTER_CLASS).toRegex()

infix fun Regex.startsIn(text: String) = matchesAt(text, 0)

/** 문자열만으로 `.`, `..`, 겹친 `/`를 정리한다. 파일 시스템은 보지 않는다. */
fun normalize(path: String): String {
    val absolute = path.startsWith("/")
    val parts = path.split("/").fold(emptyList<String>()) { kept, part ->
        when {
            part.isEmpty() || part == "." -> kept
            part != ".." -> kept + part
            kept.isNotEmpty() && kept.last() != ".." -> kept.dropLast(1)
            absolute -> kept
            else -> kept + part
        }
    }
    return ((if (absolute) "/" else "") + parts.joinToString("/")).ifEmpty { "." }
}

fun isInside(path: String, folder: String) =
    normalize(folder).let { path == it || path.startsWith(it.trimEnd('/') + "/") }

/** 맨 앞의 `~`를 홈 폴더로 바꾼다. */
fun expandHome(path: String): String {
    if (path != "~" && !path.startsWith("~/")) return path
    return (System.getenv("HOME") ?: System.getProperty("user.home")) + path.drop(1)
}

fun baseName(path: String) = path.substringAfterLast('/')
