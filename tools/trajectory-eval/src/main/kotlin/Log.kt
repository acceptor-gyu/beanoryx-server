import tools.jackson.core.JacksonException
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.core.ObjectReadContext
import tools.jackson.core.json.JsonFactory

/** 판정에 쓰는 사건. 기록에 적힌 순서대로 다룬다. */
sealed interface Event

data class Human(val text: String) : Event

data class Said(val text: String) : Event

data class Call(val id: String, val name: String, val input: Map<*, *>, val cwd: String, val result: Result? = null) : Event {
    val done get() = result != null
    val error get() = result?.error == true
    val output get() = result?.output ?: ""
    val rejected get() = result?.rejected == true
    fun text(key: String) = input[key]?.toString() ?: ""
}

/** [userAllowed]는 사용자가 권한 창에서 직접 허용한 것, [rejected]는 막혀서 실행되지 않은 것이다. */
data class Result(val error: Boolean, val output: String, val userAllowed: Boolean, val rejected: Boolean)

/**
 * 사용자 요청부터 다음 요청 전까지. 도중에 끼어든 사용자 메시지도 [events]에 들어간다.
 * [broken]이면 읽을 수 없는 줄이 있다.
 */
data class Turn(val events: List<Event> = emptyList(), val broken: Boolean = false, val finalText: String = "") {
    val calls get() = events.filterIsInstance<Call>()
}

private val NOT_HUMAN = unicodeRegex(
    """\s*(<(task-notification|system-reminder|local-command|bash-|coordinator-relay)|\[Request interrupted|Stop hook feedback)""",
)
private val REMINDER = regex("<system-reminder>.*?</system-reminder>", RegexOption.DOT_MATCHES_ALL)
private val NOT_EXECUTED = regex(
    "The user doesn't want to proceed|Permission (to|for) .* denied|Claude requested permissions|PreToolUse:",
)

/** 기록 한 줄이 뜻하는 것 */
private sealed interface Row {
    data object Broken : Row
    data class Request(val text: String) : Row
    data class Added(val events: List<Event>) : Row
    data class Results(val byCallId: Map<String, Result>) : Row
}

/** [lines]는 줄바꿈을 뗀 줄들이다. 쓰는 중이라 줄바꿈 없이 끝난 마지막 줄은 깨져 있어도 넘어간다. */
fun readTurns(lines: Sequence<String>, endsWithNewline: Boolean = true): List<Turn> = collectTurns(
    sequence {
        val iterator = lines.iterator()
        for (line in iterator) {
            if (line.isBlank()) continue
            val row = try {
                readRow(parseJson(line))
            } catch (_: JacksonException) {
                if (iterator.hasNext() || endsWithNewline) Row.Broken else null
            }
            row?.let { yield(it) }
        }
    },
)

/** 이미 해석한 JSON 객체들을 턴으로 묶는다. */
fun turnsOf(rows: List<Any?>): List<Turn> = collectTurns(rows.asSequence().mapNotNull(::readRow))

private fun collectTurns(rows: Sequence<Row>): List<Turn> {
    val turns = mutableListOf(TurnBuilder())
    val calls = mutableMapOf<String, Pair<TurnBuilder, Int>>() // 호출이 들어 있는 턴과 위치
    for (row in rows) {
        when (row) {
            Row.Broken -> turns.last().broken = true
            is Row.Request -> turns += TurnBuilder().apply { events += Human(row.text) }
            is Row.Added -> for (event in row.events) {
                val turn = turns.last()
                if (event is Call) calls[event.id] = turn to turn.events.size
                turn.events += event
            }
            is Row.Results -> for ((id, result) in row.byCallId) {
                val (turn, index) = calls[id] ?: continue
                turn.events[index] = (turn.events[index] as Call).copy(result = result)
            }
        }
    }
    return turns.map { it.build() }
}

private class TurnBuilder {
    val events = mutableListOf<Event>()
    var broken = false
    fun build() = Turn(events.toList(), broken, (events.lastOrNull { it !is Human } as? Said)?.text ?: "")
}

private fun readRow(row: Any?): Row? {
    if (row !is Map<*, *> || row["isSidechain"] == true) return null
    val attachment = row["attachment"] as? Map<*, *>
    if (attachment?.get("type") == "queued_command") {
        val text = contentText(attachment["prompt"])
        return if (text.isEmpty() || NOT_HUMAN startsIn text) null else Row.Added(listOf(Human(text)))
    }
    val content = (row["message"] as? Map<*, *> ?: return null)["content"]
    val blocks = (content as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
    return when (row["type"]) {
        "assistant" -> Row.Added(blocks.mapNotNull { readAssistantBlock(it, row["cwd"] as? String ?: "") })
        "user" -> readUserRow(row, content, blocks)
        else -> null
    }
}

private fun readAssistantBlock(block: Map<*, *>, cwd: String): Event? = when (block["type"]) {
    "text" -> Said(block["text"] as? String ?: "")
    "tool_use" -> Call("${block["id"]}", "${block["name"]}", block["input"] as? Map<*, *> ?: emptyMap<Any, Any>(), cwd)
    else -> null
}

private fun readUserRow(row: Map<*, *>, content: Any?, blocks: List<Map<*, *>>): Row? {
    val results = blocks.filter { it["type"] == "tool_result" }
    if (results.isNotEmpty()) return Row.Results(results.associate { "${it["tool_use_id"]}" to readResult(it, row) })
    val text = REMINDER.replace(contentText(content), "")
    val ignored = row["isMeta"] == true || row["isCompactSummary"] == true || text.isBlank() || NOT_HUMAN startsIn text
    return if (ignored) null else Row.Request(text)
}

private fun readResult(block: Map<*, *>, row: Map<*, *>): Result {
    val error = block["is_error"] == true
    val output = contentText(block["content"])
    val permission = row["permissionDecision"] as? Map<*, *> ?: emptyMap<Any, Any>()
    return Result(
        error = error,
        output = output,
        userAllowed = permission["decision"] == "accept" && "${permission["source"]}".startsWith("user"),
        rejected = error && (permission["decision"] == "reject" || NOT_EXECUTED startsIn output),
    )
}

private fun contentText(content: Any?): String = when (content) {
    is String -> content
    is List<*> -> content.filterIsInstance<Map<*, *>>().filter { it["type"] == "text" }.joinToString("\n") { it["text"] as? String ?: "" }
    else -> ""
}

private val JSON = JsonFactory()

/** JSON을 Map, List, String, Number, Boolean, null로 바꾼다. */
fun parseJson(text: String): Any? = JSON.createParser(ObjectReadContext.empty(), text).use { parser ->
    parser.nextToken()
    readValue(parser).also {
        if (parser.nextToken() != null) throw tools.jackson.core.exc.StreamReadException(parser, "extra data")
    }
}

private fun readValue(parser: JsonParser): Any? = when (parser.currentToken()) {
    JsonToken.START_OBJECT -> buildMap {
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            val key = parser.currentName()
            parser.nextToken()
            put(key, readValue(parser))
        }
    }
    JsonToken.START_ARRAY -> buildList { while (parser.nextToken() != JsonToken.END_ARRAY) add(readValue(parser)) }
    JsonToken.VALUE_STRING -> parser.string
    JsonToken.VALUE_NUMBER_INT, JsonToken.VALUE_NUMBER_FLOAT -> parser.numberValue
    JsonToken.VALUE_TRUE -> true
    JsonToken.VALUE_FALSE -> false
    JsonToken.VALUE_NULL -> null
    else -> throw tools.jackson.core.exc.StreamReadException(parser, "empty")
}
