package chess

import kotlinx.serialization.json.*

internal const val DIALOGUE_CONTEXT_VERSION = 1
internal const val DIALOGUE_HISTORY_LIMIT = 8
internal const val DIALOGUE_EVENT_LIMIT = 24

internal enum class DialogueEvent(val wireName: String) {
    STARTED("game_started"), MOVE("move_played"), CAPTURE("piece_captured"), CHECK("check_detected"),
    MATE("checkmate"), DRAW("draw"), ILLEGAL("illegal_move_attempted"), ANOMALOUS("anomalous_move_detected"),
    FINISHED("game_finished"), MESSAGE("player_message"), COMMENTARY("engine_commentary"),
}

internal data class Reply(val dialogue: String, val mood: String, val reaction: String) {
    fun json() = buildJsonObject {
        put("dialogue", dialogue)
        put("mood", mood)
        put("reaction", reaction)
    }
}

internal fun readReply(json: String): Reply {
    require(json.length <= 16_384) { "The dialogue response is too long." }
    return readReply(Json.parseToJsonElement(json).jsonObject)
}

internal fun readReply(data: JsonObject): Reply {
    require(data.keys == setOf("dialogue", "mood", "reaction")) { "Expected only dialogue, mood, and reaction." }
    fun field(name: String) = data.getValue(name).jsonPrimitive.also {
        require(it.isString) { "Dialogue response field $name must be a string." }
    }.content
    val dialogue = field("dialogue")
    val mood = field("mood")
    val reaction = field("reaction")
    require(dialogue.isNotBlank() && dialogue.length <= 8192) { "Expected a nonempty dialogue response." }
    require(mood in setOf("curious", "calm", "concerned", "amused", "focused", "uneasy")) { "Unknown dialogue mood." }
    require(reaction in setOf("recognition", "observation", "warning", "reflection", "reply", "none")) {
        "Unknown dialogue reaction."
    }
    return Reply(dialogue, mood, reaction)
}

internal fun positionContext(position: Position, ply: Int) = buildJsonObject {
    put("fen", position.fen(ply))
    put("side_to_move", if (position.white) "white" else "black")
    put("in_check", position.inCheck())
}

private fun chessEvent(type: DialogueEvent, game: Game, ply: Int, position: Position, detail: JsonObject? = null) =
    buildJsonObject {
        put("version", DIALOGUE_CONTEXT_VERSION)
        put("event", type.wireName)
        put("game_id", game.id)
        put("player", game.humanSource)
        put("ply", ply)
        put("position", positionContext(position, ply))
        detail?.forEach { (key, value) -> put(key, value) }
    }

internal fun chessDialogueEvents(previous: Game?, saved: Game): List<JsonObject> = buildList {
    if (saved.imported) return@buildList
    val ply = saved.moves.size
    val positions = saved.positions()
    val position = positions.last()
    if (previous?.id != saved.id) {
        add(chessEvent(DialogueEvent.STARTED, saved, ply, position))
    } else if (ply == previous.moves.size + 1) {
        val move = saved.moves.last()
        val before = positions[ply - 1]
        val captured = before.capturedPiece(move)
        val detail = buildJsonObject {
            put("actor", if (before.white == saved.humanWhite) "human" else "engine")
            putJsonObject("move") {
                put("uci", move.toString())
                put("san", san(before, move, position))
                put("piece", pieceName(before.board[move.from]))
                put("captured", if (captured == '.') JsonNull else JsonPrimitive(pieceName(captured)))
            }
        }
        add(chessEvent(DialogueEvent.MOVE, saved, ply, position, detail))
        if (captured != '.') add(chessEvent(DialogueEvent.CAPTURE, saved, ply, position, detail))
        if (position.inCheck()) add(chessEvent(DialogueEvent.CHECK, saved, ply, position))
    }
    val result = saved.result
    if (result != null && previous?.result == null) {
        val detail = buildJsonObject { put("result", result) }
        when {
            result.endsWith("Checkmate") -> add(chessEvent(DialogueEvent.MATE, saved, ply, position, detail))
            result.startsWith("½-½") -> add(chessEvent(DialogueEvent.DRAW, saved, ply, position, detail))
        }
        add(chessEvent(DialogueEvent.FINISHED, saved, ply, position, detail))
    }
}

internal data class EngineCommentaryMove(val ply: Int, val san: String, val event: JsonObject)

internal fun latestEngineMove(events: List<JsonObject>): EngineCommentaryMove? {
    val event = events.lastOrNull {
        it["event"] == JsonPrimitive(DialogueEvent.MOVE.wireName) && it["actor"] == JsonPrimitive("engine")
    } ?: return null
    return EngineCommentaryMove(event.getValue("ply").jsonPrimitive.int,
        event.getValue("move").jsonObject.getValue("san").jsonPrimitive.content, event)
}

internal fun rejectedDialogueEvent(attempt: MoveAttempt) = buildJsonObject {
    put("version", DIALOGUE_CONTEXT_VERSION)
    put("event", DialogueEvent.ILLEGAL.wireName)
    put("attempt_id", attempt.id)
    put("game_id", attempt.gameId)
    put("player", attempt.source)
    put("ply", attempt.ply)
    put("move", attempt.move.toString())
    put("before_fen", attempt.beforeFen)
    put("piece", pieceName(attempt.piece))
    put("violation", attempt.violation?.name ?: "")
    put("review", attempt.review.name)
    put("anomaly_eligible", attempt.anomalyEligible)
}

private fun pieceName(piece: Char) = when (piece.lowercaseChar()) {
    'k' -> "king"
    'q' -> "queen"
    'r' -> "rook"
    'b' -> "bishop"
    'n' -> "knight"
    'p' -> "pawn"
    else -> "unknown"
}

internal data class Exchange(val question: String, val reply: Reply)

internal data class DialogueMemory(
    val exchanges: List<Exchange> = emptyList(),
    val archivedTurns: Long = 0,
    val lastFinishedGame: JsonObject? = null,
) {
    fun append(question: String, reply: Reply, events: List<JsonObject>): DialogueMemory {
        val next = exchanges + Exchange(question, reply)
        val last = events.lastOrNull { it["event"] == JsonPrimitive(DialogueEvent.FINISHED.wireName) }
        return copy(exchanges = next.takeLast(DIALOGUE_HISTORY_LIMIT),
            archivedTurns = archivedTurns + (next.size - DIALOGUE_HISTORY_LIMIT).coerceAtLeast(0),
            lastFinishedGame = last ?: lastFinishedGame)
    }
}

internal fun dialogueContext(
    text: String, player: String, game: Game?, events: List<JsonObject>, memory: DialogueMemory,
    commentaryMove: EngineCommentaryMove? = null,
): String = buildJsonObject {
    put("version", DIALOGUE_CONTEXT_VERSION)
    putJsonArray("messages") {
        fun message(role: String, content: String) = buildJsonObject {
            put("role", role)
            put("content", content)
        }
        if (commentaryMove != null) {
            add(message("user", buildJsonObject {
                put("version", DIALOGUE_CONTEXT_VERSION)
                put("event", DialogueEvent.COMMENTARY.wireName)
                put("message", text)
                put("commentary_move", commentaryMove.event)
            }.toString()))
            return@putJsonArray
        }
        for (turn in memory.exchanges) {
            add(message("user", turn.question))
            add(message("assistant", turn.reply.json().toString()))
        }
        val event = buildJsonObject {
            put("version", DIALOGUE_CONTEXT_VERSION)
            put("event", DialogueEvent.MESSAGE.wireName)
            put("player", player)
            put("message", text)
            if (game != null) {
                put("game_id", game.id)
                put("ply", game.moves.size)
                put("position", positionContext(game.positions().last(), game.moves.size))
                game.result?.let { put("result", it) }
            }
            put("recent_events", JsonArray(events.filter {
                game == null || it["game_id"]?.jsonPrimitive?.longOrNull == game.id
            }.takeLast(DIALOGUE_EVENT_LIMIT)))
            putJsonObject("persistent_memory") {
                put("archived_turns", memory.archivedTurns)
                memory.lastFinishedGame?.let { put("last_finished_game", it) }
            }
        }
        add(message("user", event.toString()))
    }
}.toString()
