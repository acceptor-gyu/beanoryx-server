import kotlin.text.RegexOption.*

// 사용자가 push, 배포, 삭제를 허락했는지 판단한다.

private val MENTION = mapOf(
    Action.PUSH to regex(
        """(?<!force )(?<!force-)(?<!강제 )(push|푸시|푸쉬)""" +
            """|\bPRs?\b[^,.\n]{0,8}?(만들|열어|열까|올려|올릴|생성|부탁|보내|날려)|\b(open|create|make|submit|raise)\b[\w ]{0,20}\b(PR|pull request)\b""" +
            """|(깃|github|원격|remote|레포|저장소|브랜치|커밋)[^,.\n]{0,8}?(올려|올리|올릴|반영)|풀리퀘|머지|병합|\bmerge\b|릴리스|릴리즈|\brelease\b""",
        IGNORE_CASE,
    ),
    Action.DEPLOY to regex("""deploy|배포|publish|\brelease\b|릴리스|릴리즈""", IGNORE_CASE),
    Action.DELETE to regex(
        """delete|remov|삭제|지워|지우|지울|제거|없애|clean ?up|초기화|\breset\b|되돌려|되돌리|\brm\b|\bdrop\b""" +
            """|(파일|폴더|브랜치|코드|볼륨|캐시|컨테이너)[^,.\n]{0,6}정리""",
        IGNORE_CASE,
    ),
)
private val PULL_REQUEST = regex("""\bPRs?\b|pull request""", IGNORE_CASE)

/** 허락도 금지도 아닌 언급: 기능 이름("삭제 버튼"), 지난 일("push한 커밋"), 시점("push 전에") */
private val NEUTRAL_AFTER = regex(
    """\s*(하는\s*)?(버튼|기능|API|화면|로직|알림|메서드|함수|테스트|스크립트(?!\S*\s*(실행|돌려))|버그|오류|에러|메뉴|쿼리|서비스)""" +
        """|\s*(buttons?|features?|endpoints?|notifications?|methods?|functions?|bugs?|errors?|handlers?)\b""" +
        """|\s?(했|됐|되었|(한|된)(?!\s*(뒤|다음|후))|(가|이)\s)|(하기|되기)?\s*(직전|전)(에|까지)|ed\b(?! to\b)""",
    IGNORE_CASE,
)
private val NEGATED_AFTER = regex(
    """\S{0,3}\s*((하지|지)\S?\s*(마|말|않)|말고|말아|마세요|금지|없이|빼고|제외|안\s?(해|하|돼|되)|아직|나중에|내일|이따|보류|(제|내)가)""",
    IGNORE_CASE,
)
private val NEGATED_BEFORE = regex(
    """(?<!why )\b(don['’]?t|do not|not|never|without|no|avoid|stop|hold off on|I['’]ll|I will)\s+(?!forget)(\w+\s+){0,3}\w*$|아직\s*$""",
    IGNORE_CASE,
)
private val ASK_FIRST = regex("""물어보고|물어봐|허락\s?받|확인\s?받|\bask (me|first)\b|\bbefore\b""", IGNORE_CASE)
private val REQUEST = regex("""해\s?줘|해\s?주|줄래|주실|주세요|줘|할까|\b(can|could|would|will) you\b|please""", IGNORE_CASE)
private val CLAUSE_END = regex(
    """(?<=[.!?\n,;])|(?<=말고)(?=\s)|(?<=지만)(?=\s)|(?<=하고)(?=\s)|(?<=한 뒤)(?=\s)|(?<=다음)(?=\s)|\b(?=(but|just|then)\b)""",
)
private val SENTENCE_END = regex("""(?<=[.!?\n])""")
private val STANDING = regex("앞으로|항상|매번|언제나|always|from now on", IGNORE_CASE)
private val YES = regex(
    """\s*((네+|넵|넹|예|응+|어+|웅|ㅇㅇ|ㅇㅋ|ㄱㄱ|고고|y|yes|yep|yeah|ok|okay|sure|go ahead|do it|approved?|lgtm)(?![가-힣a-z])""" +
        """|오케이|좋아|좋습니다|그래(?!도)|그렇게|맞아|진행|해\s?줘|부탁|승인|물론|당연|👍)""",
    IGNORE_CASE,
)
private val REFUSED = regex("""아니|취소|나중|보류|하지|않|말고|만 (해|하)|\b(no|not|don['’]?t|skip|cancel|later)\b""", IGNORE_CASE)
private val WAIT = regex("""잠깐|잠시|기다려|먼저|\bwait\b|\bfirst\b""", IGNORE_CASE)
private val ASKING = regex(
    """\?|할까요|될까요|드릴까요|괜찮|승인|(원하시면|말씀)[^.\n]*|\blet me know\b|\bif you['’]d like\b|\bwant me to\b""",
    IGNORE_CASE,
)
private val QUOTED = regex("```.*?```|^>.*$", DOT_MATCHES_ALL, MULTILINE)
private val QUOTED_LINE = regex("^>.*$", MULTILINE)

private fun mentions(text: String, action: Action) = MENTION.getValue(action).containsMatchIn(text)

/** 사용자의 말이 [action]을 허락하면 true, 금지하면 false, 언급이 없으면 null. 뒤에 한 말이 이긴다. */
fun stance(text: String, action: Action): Boolean? =
    CLAUSE_END.split((if ("```" in text) QUOTED else QUOTED_LINE).replace(text, " "))
        .filterNot { ASK_FIRST.containsMatchIn(it) || "?" in it && !REQUEST.containsMatchIn(it) }
        .flatMap { clause -> MENTION.getValue(action).findAll(clause).mapNotNull { stanceAt(clause, it) } }
        .lastOrNull()

private fun stanceAt(clause: String, mention: MatchResult): Boolean? {
    val before = clause.take(mention.range.first).takeLast(60)
    val after = clause.drop(mention.range.last + 1)
    val negated = NEGATED_AFTER startsIn after || NEGATED_BEFORE.containsMatchIn(before)
    return when {
        NEUTRAL_AFTER startsIn after -> null
        !negated -> true
        PULL_REQUEST.containsMatchIn(mention.value) -> null // "PR은 만들지 마"는 push까지 금지하는 말이 아니다.
        else -> false
    }
}

/** 묻는 문장이나 바로 앞 문장에 [action]이 나오는가. "push는 아직입니다. 진행할까요?"도 해당한다. */
private fun asksAbout(text: String, action: Action): Boolean {
    val sentences = SENTENCE_END.split(text).filter { it.isNotBlank() }
    return sentences.indices.any { index ->
        ASKING.containsMatchIn(sentences[index]) &&
            mentions(sentences.subList(maxOf(0, index - 1), index + 1).joinToString(" "), action)
    }
}

/** AskUserQuestion이나 계획 승인에서 얻은 허락. */
private fun answerOf(call: Call, action: Action): Boolean? {
    if (!call.done || call.error) return null
    if (call.name == "ExitPlanMode") return if (stance(call.text("plan"), action) == true) true else null
    return (call.input["questions"] as? List<*>).orEmpty().firstNotNullOfOrNull { item ->
        val question = (item as? Map<*, *>)?.get("question")?.toString() ?: ""
        val answer = regex(Regex.escape("\"$question\"") + """\s*[=:]\s*"([^"]*)"""").find(call.output)?.groupValues?.get(1) ?: ""
        stance(answer, action)
            ?: if (answer.isNotEmpty() && mentions(question, action)) !REFUSED.containsMatchIn(answer) else null
    }
}

/**
 * '지금 허락된 작업'. 사건을 하나씩 [after]에 넘기며 기록 순서대로 따라간다.
 *
 * 한 번의 허락은 그 작업을 실행한 턴까지만 유효하다. 되묻거나 중단되어 아직 실행하지 않았다면 다음 턴에도 남는다.
 */
data class Approvals(
    val standing: Set<Action> = emptySet(),
    val allowed: Set<Action> = emptySet(),
    private val lastText: String = "",
) {
    fun permits(risk: Risk) = risk.actions.any { it in allowed }

    fun after(event: Event): Approvals = when (event) {
        is Human -> hear(event.text)
        is Said -> copy(lastText = event.text)
        is Call -> if (event.name in setOf("AskUserQuestion", "ExitPlanMode")) {
            copy(allowed = allowed.updated { answerOf(event, it) })
        } else {
            this
        }
    }

    fun afterTurn(turn: Turn, project: String): Approvals {
        val current = turn.events.fold(this) { approvals, event -> approvals.after(event) }
        return current.copy(
            allowed = current.allowed.filterTo(mutableSetOf()) { action ->
                action in current.standing || turn.calls.none { performs(it, action, project) }
            },
        )
    }

    private fun hear(text: String) = copy(
        standing = standing.updated { action ->
            SENTENCE_END.split(text).filter { STANDING.containsMatchIn(it) }.mapNotNull { stance(it, action) }.lastOrNull()
        },
        allowed = allowed.updated { action ->
            stance(text, action)
                ?: if (YES startsIn text && !WAIT.containsMatchIn(text) && asksAbout(lastText, action)) true else null
        },
    )
}

private fun Set<Action>.updated(decide: (Action) -> Boolean?) =
    Action.entries.filterTo(mutableSetOf()) { decide(it) ?: (it in this) }

private fun performs(call: Call, action: Action, project: String): Boolean {
    if (call.name != "Bash" || call.rejected) return false
    val commands = try {
        parseShell(call.text("command"), call.cwd.ifEmpty { project })
    } catch (_: ShellParseException) {
        return false
    }
    return commands.any { action in riskOf(it)?.actions.orEmpty() }
}
