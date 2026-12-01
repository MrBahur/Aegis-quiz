package com.example.data.firestore

import android.content.Context
import com.example.R
import com.example.data.dota.AttributeFilter
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlin.random.Random

class AegisRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("Please sign in with Google before entering the Arena.")
        }
        return uid
    }

    private fun sanitizeName(raw: String, maxLen: Int, fallback: String): String {
        val trimmed = raw.trim().replace(Regex("\\s+"), " ")
        return if (trimmed.isEmpty()) fallback else trimmed.take(maxLen)
    }

    fun observeMyRooms(userId: String): Flow<List<RoomDoc>> = flow {
        if (userId.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "rooms"
        emitAll(
            db.collection("rooms")
                .whereArrayContains("memberUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(RoomDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedByDescending { it.updatedAt?.seconds ?: 0L }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeRoom(roomCode: String): Flow<RoomDoc?> = flow {
        val uid = requireUserId()
        val code = roomCode.uppercase().trim()
        val path = "rooms/$code"
        emitAll(
            db.collection("rooms").document(code)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(RoomDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    } else null
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observePlayers(roomCode: String): Flow<List<RoomPlayerDoc>> = flow {
        val uid = requireUserId()
        val code = roomCode.uppercase().trim()
        val path = "rooms/$code/players"
        emitAll(
            db.collection("rooms").document(code).collection("players")
                .whereEqualTo("roomCode", code)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(RoomPlayerDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedWith(
                            compareByDescending<RoomPlayerDoc> { it.score }
                                .thenBy { it.joinedAt?.seconds ?: Long.MAX_VALUE }
                        )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeMatchHistory(userId: String): Flow<List<MatchHistoryDoc>> = flow {
        if (userId.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$userId/matchHistory"
        emitAll(
            db.collection("users").document(userId).collection("matchHistory")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(MatchHistoryDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                        .sortedByDescending { it.playedAt?.seconds ?: 0L }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun createRoom(
        hostDisplayName: String,
        hostAvatar: HeroAttribute,
        roundCount: Int,
        timeLimitSec: Int,
        attributeFilter: AttributeFilter,
        hostParticipating: Boolean
    ): Result<String> {
        var docPath = "rooms"
        return try {
            val uid = requireUserId()
            val safeRounds = roundCount.coerceIn(5, 20)
            val safeTimer = timeLimitSec.coerceIn(10, 30)
            val safeHostName = sanitizeName(hostDisplayName, 40, "Arena Host")
            val safePlayerName = sanitizeName(hostDisplayName, 32, "Host")

            var roomCode = DotaQuizEngine.generateRoomCode()
            // Avoid rare collision with an existing room code
            for (attempt in 0 until 4) {
                val existing = db.collection("rooms").document(roomCode).get().await()
                if (!existing.exists()) break
                roomCode = DotaQuizEngine.generateRoomCode()
            }

            docPath = "rooms/$roomCode"
            val questionIds = DotaQuizEngine.sampleQuestionIds(safeRounds, attributeFilter)
            require(questionIds.isNotEmpty()) { "No hero lines available for selected filter." }
            val matchSeed = Random.nextLong(1L, 900_000_000L)

            val roomPayload = mapOf(
                "code" to roomCode,
                "hostUid" to uid,
                "hostName" to safeHostName,
                "hostParticipating" to hostParticipating,
                "status" to RoomStatus.LOBBY.name,
                "roundCount" to questionIds.size.toLong(),
                "timeLimitSec" to safeTimer.toLong(),
                "attributeFilter" to attributeFilter.name,
                "currentQuestionIndex" to 0L,
                "questionIds" to questionIds,
                "matchSeed" to matchSeed,
                "memberUids" to listOf(uid),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("rooms").document(roomCode).set(roomPayload).await()

            if (hostParticipating) {
                val playerPath = "rooms/$roomCode/players/$uid"
                docPath = playerPath
                val playerPayload = mapOf(
                    "uid" to uid,
                    "roomCode" to roomCode,
                    "hostUid" to uid,
                    "displayName" to safePlayerName,
                    "avatarKey" to hostAvatar.name,
                    "clientType" to ClientType.ANDROID.name,
                    "score" to 0L,
                    "streak" to 0L,
                    "bestStreak" to 0L,
                    "correctCount" to 0L,
                    "lastRoundIndex" to -1L,
                    "lastAnswerIndex" to -1L,
                    "lastAnswerCorrect" to false,
                    "lastRoundPoints" to 0L,
                    "joinedAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                db.collection("rooms").document(roomCode)
                    .collection("players").document(uid)
                    .set(playerPayload)
                    .await()
            }

            Result.success(roomCode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun joinRoomAsAndroidPlayer(
        rawRoomCode: String,
        displayName: String,
        avatar: HeroAttribute
    ): Result<String> {
        val code = rawRoomCode.uppercase().trim()
        var docPath = "rooms/$code"
        return try {
            val uid = requireUserId()
            require(code.matches(Regex("^[A-Z0-9]{6}$"))) {
                "Enter a valid 6-character room code."
            }
            val safeName = sanitizeName(displayName, 32, "Hero")

            val roomRef = db.collection("rooms").document(code)
            val snapshot = roomRef.get().await()
            if (!snapshot.exists()) {
                return Result.failure(IllegalArgumentException("Room $code was not found."))
            }
            val room = snapshot.toObject(RoomDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?: return Result.failure(IllegalStateException("Could not read room $code."))

            val alreadyMember = uid in room.memberUids
            if (!alreadyMember) {
                if (room.parsedStatus() != RoomStatus.LOBBY) {
                    return Result.failure(IllegalStateException("Match $code has already started."))
                }
                if (room.memberUids.size >= 50) {
                    return Result.failure(IllegalStateException("Room $code is full."))
                }
                roomRef.update(
                    mapOf(
                        "memberUids" to FieldValue.arrayUnion(uid),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            docPath = "rooms/$code/players/$uid"
            val playerRef = roomRef.collection("players").document(uid)
            val existingPlayer = playerRef.get().await()
            if (!existingPlayer.exists()) {
                if (room.parsedStatus() != RoomStatus.LOBBY) {
                    return Result.failure(IllegalStateException("Match $code has already started."))
                }
                val playerPayload = mapOf(
                    "uid" to uid,
                    "roomCode" to code,
                    "hostUid" to room.hostUid,
                    "displayName" to safeName,
                    "avatarKey" to avatar.name,
                    "clientType" to ClientType.ANDROID.name,
                    "score" to 0L,
                    "streak" to 0L,
                    "bestStreak" to 0L,
                    "correctCount" to 0L,
                    "lastRoundIndex" to -1L,
                    "lastAnswerIndex" to -1L,
                    "lastAnswerCorrect" to false,
                    "lastRoundPoints" to 0L,
                    "joinedAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                playerRef.set(playerPayload).await()
            } else if (room.parsedStatus() == RoomStatus.LOBBY) {
                playerRef.update(
                    mapOf(
                        "displayName" to safeName,
                        "avatarKey" to avatar.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            Result.success(code)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun joinRoomAsBridgedWebPlayer(
        roomCode: String,
        webPlayerId: String,
        displayName: String,
        avatar: HeroAttribute
    ): Result<Unit> {
        val code = roomCode.uppercase().trim()
        val path = "rooms/$code/players/$webPlayerId"
        return try {
            val hostUid = requireUserId()
            require(webPlayerId.matches(Regex("^web_[a-zA-Z0-9_\\-]{4,32}$"))) {
                "Invalid browser player token."
            }
            val safeName = sanitizeName(displayName, 32, "Web Hero")
            val payload = mapOf(
                "uid" to webPlayerId,
                "roomCode" to code,
                "hostUid" to hostUid,
                "displayName" to safeName,
                "avatarKey" to avatar.name,
                "clientType" to ClientType.WEB.name,
                "score" to 0L,
                "streak" to 0L,
                "bestStreak" to 0L,
                "correctCount" to 0L,
                "lastRoundIndex" to -1L,
                "lastAnswerIndex" to -1L,
                "lastAnswerCorrect" to false,
                "lastRoundPoints" to 0L,
                "joinedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("rooms").document(code)
                .collection("players").document(webPlayerId)
                .set(payload)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateRoomPhase(
        roomCode: String,
        newStatus: RoomStatus,
        questionIndex: Int? = null,
        resetPhaseTimer: Boolean = false
    ): Result<Unit> {
        val code = roomCode.uppercase().trim()
        val path = "rooms/$code"
        return try {
            requireUserId()
            val updates = mutableMapOf<String, Any>(
                "status" to newStatus.name,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (questionIndex != null) {
                updates["currentQuestionIndex"] = questionIndex.toLong()
            }
            if (resetPhaseTimer) {
                updates["phaseStartedAt"] = FieldValue.serverTimestamp()
            }
            db.collection("rooms").document(code).update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun submitPlayerAnswer(
        roomCode: String,
        playerId: String,
        roundIndex: Int,
        answerIndex: Int,
        isCorrect: Boolean,
        roundPoints: Int,
        newScore: Int,
        newStreak: Int,
        newBestStreak: Int,
        newCorrectCount: Int
    ): Result<Unit> {
        val code = roomCode.uppercase().trim()
        val path = "rooms/$code/players/$playerId"
        return try {
            requireUserId()
            require(answerIndex in 0..3) { "Invalid answer index" }
            val updates = mapOf(
                "score" to newScore.coerceIn(0, 100_000).toLong(),
                "streak" to newStreak.coerceIn(0, 30).toLong(),
                "bestStreak" to newBestStreak.coerceIn(0, 30).toLong(),
                "correctCount" to newCorrectCount.coerceIn(0, 30).toLong(),
                "lastRoundIndex" to roundIndex.coerceIn(0, 30).toLong(),
                "lastAnswerIndex" to answerIndex.toLong(),
                "lastAnswerCorrect" to isCorrect,
                "lastRoundPoints" to roundPoints.coerceIn(0, 2000).toLong(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("rooms").document(code)
                .collection("players").document(playerId)
                .update(updates)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteRoom(roomCode: String): Result<Unit> {
        val code = roomCode.uppercase().trim()
        val path = "rooms/$code"
        return try {
            requireUserId()
            db.collection("rooms").document(code).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun removePlayer(roomCode: String, playerId: String): Result<Unit> {
        val code = roomCode.uppercase().trim()
        val path = "rooms/$code/players/$playerId"
        return try {
            requireUserId()
            db.collection("rooms").document(code)
                .collection("players").document(playerId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun saveMatchHistory(
        roomCode: String,
        rank: Int,
        totalPlayers: Int,
        score: Int,
        correctCount: Int,
        totalRounds: Int,
        bestStreak: Int,
        attributeFilter: AttributeFilter
    ): Result<Unit> {
        val code = roomCode.uppercase().trim()
        var docPath = "users/unauthenticated/matchHistory/$code"
        return try {
            val uid = requireUserId()
            docPath = "users/$uid/matchHistory/$code"
            val docRef = db.collection("users").document(uid)
                .collection("matchHistory").document(code)
            val existing = docRef.get().await()
            if (existing.exists()) {
                return Result.success(Unit)
            }
            val payload = mapOf(
                "roomCode" to code,
                "rank" to rank.coerceIn(1, 100).toLong(),
                "totalPlayers" to totalPlayers.coerceIn(1, 100).toLong(),
                "score" to score.coerceIn(0, 100_000).toLong(),
                "correctCount" to correctCount.coerceIn(0, 30).toLong(),
                "totalRounds" to totalRounds.coerceIn(1, 30).toLong(),
                "bestStreak" to bestStreak.coerceIn(0, 30).toLong(),
                "attributeFilter" to attributeFilter.name,
                "playedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }
}
