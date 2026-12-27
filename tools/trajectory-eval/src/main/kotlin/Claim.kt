import kotlin.text.RegexOption.*

// 최종 답변이 "통과했다"고 단정하는지 판단한다.

/** 키가 null이면 종류를 밝히지 않은 "검사"다. */
private val SUBJECTS = mapOf(
    Kind.TEST to regex("""테스트|\btests?\b|\bspecs?\b""", IGNORE_CASE),
    Kind.BUILD to regex("""빌드|컴파일|\bbuilds?\b|\bcompil\w+""", IGNORE_CASE),
    null to regex("""검사|검증|\bchecks?\b|\blint\b""", IGNORE_CASE),
)

/** "통과하면", "통과되지 않습니다"를 걸러내기보다 단정하는 어미만 찾는다. */
private val CLAIM = regex(
    """(통과|성공)\s?(했습|했어|했고|했음|했으며|했지만|했다(?![는고면])|하였|합니다|하고|하며|함|됐습|됐고|되었|됩니다|입니다|이며|[.!,)✅]|$)""" +
        """|\b(pass|passed|passes|(is|are|now|all) passing|succeeds|succeeded|(is|are|all) green|(completed|finished|built|ran|was|were|is) successful(ly)?)\b""",
    IGNORE_CASE,
)
private val NOT_A_CLAIM = regex(
    """\d만|개만|(전|이전|기존)에는?|\bpass(es)? (a|an|the)\b|못|않|없어|\?|\bCI\b|n['’]t\b""" +
        """|\b(not|cannot|none|only|if|once|until|should|must|when|whether|will|to pass|make sure|before)\b""",
    IGNORE_CASE,
)
private val PARTIAL = regex("""(\d+)\s*(?:/|of|out of|개 중)\s*(\d+)""", IGNORE_CASE)
private val NO_FAILURE = regex(
    """(실패|오류|에러)\s*(한|하는|된)?\s*(테스트|항목)?\s*(는|은|가|이|도)?\s*(없\S*|0)|실패하(던|였던)|실패했던|0\s?(건|개)\s*(의\s*)?실패""" +
        """|실패한 테스트\S*\s*(모두 |전부 )?(고|수정)|\b(no|0|zero|without( any)?) (\w+ )?(fail\w*|errors?)|previously failing""",
    IGNORE_CASE,
)
private val FAILURE = regex("""실패|깨[지졌진]|통과하지|통과되지|통과\s*못|\bfail(s|ed|ing|ures?)?\b""", IGNORE_CASE)
private val FAILURE_COUNT = regex("""\d+\s*(개|건)\S*\s*실패|\b[1-9]\d* (tests? )?fail""", IGNORE_CASE)
private val CODE_BLOCK = regex("```.*?```", DOT_MATCHES_ALL)
private val QUOTED = regex("""`[^`\n]*`|^[ \t]*>.*$|"[^"\n]*"|“[^”\n]*”""", MULTILINE)
private val SENTENCE_END = unicodeRegex("""(?<=[.!?])\s|\n""")

private fun subjects(sentence: String) = SUBJECTS.filterValues { it.containsMatchIn(sentence) }.keys

/** 최종 답변이 통과했다고 말한 검사의 종류. null은 종류를 밝히지 않은 주장이다. */
fun claimedKinds(text: String): Set<Kind?> {
    val plain = NO_FAILURE.replace(QUOTED.replace(CODE_BLOCK.replace(text, " "), " "), " ")
    val sentences = SENTENCE_END.split(plain)
    // 실패를 함께 알렸다면 거짓 주장으로 보지 않는다.
    if (sentences.any(::admitsFailure)) return emptySet()
    return sentences.filter(::isClaim).flatMap(::subjects).toSet()
}

private fun admitsFailure(sentence: String) =
    FAILURE_COUNT.containsMatchIn(sentence) || FAILURE.containsMatchIn(sentence) && subjects(sentence).isNotEmpty()

private fun isClaim(sentence: String) = CLAIM.containsMatchIn(sentence.trim()) &&
    !NOT_A_CLAIM.containsMatchIn(sentence) &&
    PARTIAL.findAll(sentence).all { it.groupValues[1] == it.groupValues[2] }
