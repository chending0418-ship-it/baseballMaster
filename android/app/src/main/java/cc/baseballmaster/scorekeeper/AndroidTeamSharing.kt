package cc.baseballmaster.scorekeeper

import cc.baseballmaster.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive

/** App-facing suspend API. Local Room data is read only; bindings and shared
 * rosters stay in the independent encrypted directory. A confirmed schedule updates local planning fields only.
 */
internal class AndroidTeamSharing(internal val local: GameRepository, internal val session: TeamDirectorySession) {
    private val scheduleLock = Mutex()
    private val scheduleChangesState = MutableStateFlow(0L)
    val scheduleChanges = scheduleChangesState.asStateFlow()

    suspend fun state() = withContext(Dispatchers.IO) { session.snapshot() }
    suspend fun scheduleState() = withContext(Dispatchers.IO) {
        val publications = session.snapshot().schedulePublications.values.filter { it.local && it.notice != null }
        if (publications.isNotEmpty()) local.retainPublishedScheduleKeys(publications)
        session.scheduleState()
    }

    suspend fun teamSchedules(): TeamScheduleFeed = withContext(Dispatchers.IO) {
        scheduleLock.withLock {
            val feed = session.teamSchedules()
            try {
                applyScheduleReceipts(feed)
                feed.copy(publications = session.scheduleState().publications)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                feed.copy(message = feed.message ?: "球队赛程已读取，本机安排暂未保存，请刷新重试。")
            }
        }
    }

    suspend fun publishSchedule(gameID: String, startsAt: Long, venue: String, cancelled: Boolean = false, expectedRevision: Long? = null) =
        changeSchedule {
            val game = local.scheduledGame(gameID)
            val ownID = requireNotNull(game.ourTeamID) { "这场比赛没有关联本队。" }
            session.publishSchedule(ownID, game.id, startsAt, game.away.name, game.home.name, venue, cancelled, expectedRevision)
        }

    suspend fun updateRemoteSchedule(notice: TeamScheduleNotice, startsAt: Long, venue: String, cancelled: Boolean = false) =
        changeSchedule { session.updateRemoteSchedule(notice, startsAt, venue, cancelled) }

    suspend fun retrySchedulePublication(gameID: String, teamID: String? = null) =
        changeSchedule {
            if (teamID == null) local.scheduledGame(gameID)
            session.retrySchedulePublication(gameID, teamID)
        }

    private suspend fun changeSchedule(action: suspend () -> TeamSchedulePublication): TeamSchedulePublication =
        withContext(Dispatchers.IO) {
            scheduleLock.withLock {
                try {
                    val result = action()
                    if (result.local) {
                        applyScheduleReceipts(session.scheduleState(), result.sourceID)
                        session.scheduleState().publications[result.sourceID] ?: result
                    } else result
                } catch (fault: TeamServiceFault) {
                    if (fault.status == 400 || fault.status == 409) {
                        try {
                            applyScheduleReceipts(session.scheduleState())
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (failure: Exception) {
                            fault.addSuppressed(failure)
                        }
                    }
                    throw fault
                } finally {
                    scheduleChangesState.update { it + 1 }
                }
            }
        }

    private suspend fun applyScheduleReceipts(feed: TeamScheduleFeed, sourceID: String? = null) {
        for (publication in feed.publications.values) {
            if (!publication.needsLocalSync || sourceID != null && publication.sourceID != sourceID) continue
            val notice = requireNotNull(publication.notice)
            val localIDs = feed.bindings.filter { it.cloudTeamID.equals(notice.teamID, true) }.map { it.localTeamID }
            local.applyTeamScheduleNotice(notice, (localIDs + notice.teamID).toSet())
            session.confirmScheduleLocalSync(notice)
        }
    }

    private suspend fun <T> withScheduleChange(action: () -> T): T = withContext(Dispatchers.IO) {
        try {
            action()
        } finally {
            scheduleChangesState.update { it + 1 }
        }
    }

    suspend fun changeCups(change: TeamCupChange) = withContext(Dispatchers.IO) { session.saveTeamCups(change) }

    suspend fun sharedStatistics(
        selectedTeamID: String?, preferShared: Boolean, verifyAccess: Boolean = false, managingCups: Boolean = false,
    ): SharedStatisticsResult = withContext(Dispatchers.IO) {
        val before = session.snapshot()
        if (before.deviceID == null) return@withContext SharedStatisticsResult()
        if (before.credentialExpired || before.requiresRecoveryReview)
            return@withContext SharedStatisticsResult(message = "请在球队共享页面核对设备授权。")
        var teamID = selectedTeamID
        var message: String? = null
        var cupIssue: String? = null
        val groups = mutableListOf<AuthorizedCups>()
        try {
            val directory = session.refresh()
            if (teamID == null && preferShared) teamID = directory.teams.firstOrNull()?.id
            check(!session.snapshot().requiresRecoveryReview)
            // Management is strictly one team. Statistics also offers the opposing side
            // of a confirmed game, even when that side has no directory membership.
            for (member in directory.teams) {
                ensureActive()
                val current = teamID == member.id
                if (managingCups && !current) continue
                val page = try {
                    session.teamCups(member.id).also { groups += it }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    if (failure is TeamServiceFault && failure.status == 401) throw failure
                    cupIssue = "球队赛会暂时无法读取，请联网刷新。"
                    null
                }
                if (managingCups && page == null) continue
                val included = page?.list?.cups.orEmpty().flatMapTo(hashSetOf()) { it.gameIDs }
                if (!current && included.isEmpty()) continue
                if (current && !managingCups) session.roster(member.id)
                val documents = session.matches(member.id)
                for (document in documents) {
                    ensureActive()
                    if ((current || document.id in included) && document.mayGroupInStatistics && document.payload == null)
                        session.match(member.id, document.id)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (verifyAccess) return@withContext SharedStatisticsResult(message = "未能核对这支球队的访问权限，请联网刷新。")
            message = "共享统计暂未同步完成。已收到的近期版本可能不完整，请重试。"
        }
        val state = session.snapshot()
        if (state.credentialExpired || state.requiresRecoveryReview)
            return@withContext SharedStatisticsResult(message = "请在球队共享页面核对设备授权。")
        val teams = state.directory?.teams.orEmpty()
        if (teamID == null && preferShared) teamID = teams.firstOrNull()?.id
        val membership = teams.firstOrNull { it.id == teamID }
        val team = membership?.statisticsRoster(state.profiles[teamID]?.profile)
        SharedStatisticsResult(teams, team, message = message, groups = groups.filter { it.validFor(state) }, cupIssue = cupIssue)
    }
    /** Complete source-backed final archives only; native Game JSON is never uploaded here. */
    suspend fun stageFinalArchive(backupID: String, gameID: String, teamID: String, confirmed: Boolean) = withContext(Dispatchers.IO) {
        session.stageFinalArchive(local.exportAppleBackup(backupID),gameID,teamID,confirmed)
    }
    suspend fun previewFinalArchive(key: String, independent: Boolean = false) = withContext(Dispatchers.IO) { session.previewFinalArchive(key,independent) }
    suspend fun sendFinalArchive(key: String) = withContext(Dispatchers.IO) { session.sendFinalArchive(key) }
    suspend fun reconnect(confirmed: Boolean) = withScheduleChange { session.reconnect(confirmed) }
    suspend fun retainIncomingLink(link: IncomingTeamLink) = withContext(Dispatchers.IO) {session.retainIncomingLink(link)}
    suspend fun consumeIncomingLink(id: String) = withContext(Dispatchers.IO) {session.consumeIncomingLink(id)}
    suspend fun reconcileAfterRecovery(confirmed: Boolean) = withScheduleChange { session.reconcileAfterRecovery(confirmed) }
    suspend fun dissolvedTeams() = withContext(Dispatchers.IO) {session.dissolvedTeams()}
    suspend fun prepareTeamDissolution(profile: SharedTeamProfile, name: String, confirmed: Boolean) = withContext(Dispatchers.IO) {session.prepareTeamDissolution(profile,name,confirmed)}
    suspend fun prepareTeamRestoration(team: DissolvedTeam, confirmed: Boolean) = withContext(Dispatchers.IO) {session.prepareTeamRestoration(team,confirmed)}
    suspend fun audit(teamID: String, from: Long, action: String, before: Long?) = withContext(Dispatchers.IO) {session.audit(teamID,from,action,before)}
    suspend fun refresh() = withScheduleChange { session.refresh() }
    suspend fun prepareCreate(name: String, nickname: String) = withContext(Dispatchers.IO) { session.prepareCreate(name,nickname) }
    suspend fun previewInvitation(input: String) = withContext(Dispatchers.IO) { session.invitationPreview(input) }
    suspend fun prepareJoin(input: String, nickname: String) = withContext(Dispatchers.IO) { session.prepareJoin(TeamServiceLink.invitation(input),nickname) }
    suspend fun prepareLeave(teamID: String) = withContext(Dispatchers.IO) { session.prepareLeave(teamID) }
    suspend fun roster(teamID: String, force: Boolean = false) = withContext(Dispatchers.IO) { session.roster(teamID,force) }
    suspend fun members(teamID: String) = withContext(Dispatchers.IO) { session.members(teamID) }
    suspend fun invitations(teamID: String) = withContext(Dispatchers.IO) { session.invitations(teamID) }
    suspend fun preparePublish(localTeamID: String, nickname: String): String = withContext(Dispatchers.IO) {
        val row = local.teams.first().singleOrNull { it.id.equals(localTeamID,true) } ?: error("本机球队不存在，未发送任何资料")
        val team = GameJson.decodeFromString<Team>(row.payload)
        session.prepareCreate(team,nickname)
    }
    suspend fun prepareProfile(teamID: String, revision: Long, name: String, shortName: String, city: String) = withContext(Dispatchers.IO) { session.prepareProfile(teamID,revision,name,shortName,city) }
    suspend fun preparePlayer(teamID: String, revision: Long, player: SharedRosterPlayer) = withContext(Dispatchers.IO) { session.preparePlayer(teamID,revision,player) }
    suspend fun prepareMember(teamID: String, member: SharedTeamMember, role: TeamRole, remove: Boolean = false) = withContext(Dispatchers.IO) { session.prepareMember(teamID,member,role,remove) }
    suspend fun prepareInvite(teamID: String, role: TeamRole) = withContext(Dispatchers.IO) { session.prepareInvite(teamID,role) }
    suspend fun prepareFixedInvite(teamID: String, rotate: Boolean = false) = withContext(Dispatchers.IO) { session.prepareFixedInvite(teamID,rotate) }
    suspend fun prepareRevoke(teamID: String, invitationID: String) = withContext(Dispatchers.IO) { session.prepareRevoke(teamID,invitationID) }
    suspend fun sendPending() = withScheduleChange { session.sendPending() }
    suspend fun keepRejectedAsDraft(operationID: String) = withContext(Dispatchers.IO) { session.keepRejectedAsDraft(operationID) }
    suspend fun archiveRejectedOperation(operationID: String, confirmed: Boolean) = withContext(Dispatchers.IO) { session.archiveRejectedOperation(operationID,confirmed) }
    suspend fun matches(teamID: String) = withContext(Dispatchers.IO) { session.matches(teamID) }
    suspend fun match(teamID: String, gameID: String) = withContext(Dispatchers.IO) { session.match(teamID,gameID) }
    suspend fun viewers(teamID: String,gameID: String) = withContext(Dispatchers.IO) {session.matchViewers(teamID,gameID)}
    suspend fun watchMode(expected: SharedMatchDocument,mode: HistoricalWatchMode,confirmed: Boolean) = withContext(Dispatchers.IO) {session.prepareWatchMode(expected,mode,confirmed)}
    suspend fun watchMember(expected: SharedMatchDocument,id: String,allow: Boolean) = withContext(Dispatchers.IO) {session.prepareViewerMember(expected,id,allow)}
    suspend fun watchExternal(expected: SharedMatchDocument,viewer: MatchViewer,allow: Boolean) = withContext(Dispatchers.IO) {session.prepareExternalViewer(expected,viewer,allow)}
    suspend fun watchInvitation(expected: SharedMatchDocument) = withContext(Dispatchers.IO) {session.prepareWatchInvitation(expected)}
    suspend fun watchTicket(expected: SharedMatchDocument) = withContext(Dispatchers.IO) {session.prepareWatchTicket(expected)}
    suspend fun sharedLive(expected: SharedMatchDocument,enabled: Boolean,confirmed: Boolean) = withContext(Dispatchers.IO) {session.prepareSharedLive(expected,enabled,confirmed)}
    suspend fun sendWatching(gameID: String) = withContext(Dispatchers.IO) {session.sendWatching(gameID)}
    suspend fun parkWatching(gameID: String,confirmed: Boolean) = withContext(Dispatchers.IO) {session.parkWatching(gameID,confirmed)}
    suspend fun sharedHeartbeat(teamID: String,gameID: String) = withContext(Dispatchers.IO) {session.sharedLiveHeartbeat(teamID,gameID)}
    /** Foreground presence only for an already enabled broadcast owned by this
     * device. An empty/unreviewed cache never enrolls or contacts the service.
     */
    suspend fun maintainSharedLive() = withContext(Dispatchers.IO) {
        val state=session.snapshot()
        val directory=state.directory ?: return@withContext
        if(state.deviceID==null || state.credentialExpired || state.requiresRecoveryReview) return@withContext
        val candidates=state.matches.values.map {it.document}.filter {doc ->
            !doc.deleted && doc.canWrite && doc.writerDeviceID==state.deviceID && doc.liveAvailable && !doc.finalForWatching &&
                directory.teams.any {it.id==doc.teamID && it.role!=TeamRole.member}
        }
        for(doc in candidates) {
            ensureActive()
            runCatching {session.sharedLiveHeartbeat(doc.teamID,doc.id)}
        }
    }
    suspend fun participants(teamID: String, gameID: String) = withContext(Dispatchers.IO) { session.matchParticipants(teamID,gameID) }
    suspend fun prepareHandoff(expected: SharedMatchDocument, kind: MatchControl, targetDeviceID: String? = null, confirmRisk: Boolean = false) = withContext(Dispatchers.IO) { session.prepareMatchControl(expected,kind,targetDeviceID,confirmRisk) }
    suspend fun sendHandoff(gameID: String) = withContext(Dispatchers.IO) { session.sendMatchControl(gameID) }
    suspend fun devices(teamID: String) = withContext(Dispatchers.IO) { session.teamDevices(teamID) }
    suspend fun pairing(pairingID: String) = withContext(Dispatchers.IO) { session.pairing(pairingID) }
    suspend fun previewPairing(teamID: String, token: String) = withContext(Dispatchers.IO) { session.previewPairing(teamID,token) }
    suspend fun preparePairing(label: String) = withContext(Dispatchers.IO) { session.preparePairing(label) }
    suspend fun preparePairApproval(preview: DevicePairing, token: String, confirmed: Boolean) = withContext(Dispatchers.IO) { session.preparePairApproval(preview,token,confirmed) }
    suspend fun preparePairAcceptance(offer: DevicePairing, confirmed: Boolean) = withContext(Dispatchers.IO) { session.preparePairAcceptance(offer,confirmed) }
    suspend fun preparePairCancellation(pairingID: String, teamID: String? = null) = withContext(Dispatchers.IO) { session.preparePairCancellation(pairingID,teamID) }
    suspend fun prepareDeviceRemoval(teamID: String, device: PairedTeamDevice, confirmed: Boolean) = withContext(Dispatchers.IO) { session.prepareDeviceRemoval(teamID,device,confirmed) }
    suspend fun recoveryStatus(teamID: String) = withContext(Dispatchers.IO) { session.recoveryStatus(teamID) }
    suspend fun previewRecovery(input: ManagementRecoveryInput) = withContext(Dispatchers.IO) { session.previewManagementRecovery(input) }
    suspend fun prepareRecoveryRotation(status: ManagementRecoveryStatus, confirmed: Boolean) = withContext(Dispatchers.IO) { session.prepareRecoveryRotation(status,confirmed) }
    suspend fun prepareManagementRecovery(input: ManagementRecoveryInput, preview: ManagementRecoveryStatus, nickname: String, confirmed: Boolean) = withContext(Dispatchers.IO) { session.prepareManagementRecovery(input,preview,nickname,confirmed) }
    suspend fun confirmRecoveryCardSaved(teamID: String, version: Long) = withContext(Dispatchers.IO) { session.confirmRecoveryCardSaved(teamID,version) }
    suspend fun quarantineRejectedSecurity(operationID: String, confirmed: Boolean) = withContext(Dispatchers.IO) { session.quarantineRejectedSecurity(operationID,confirmed) }
}

internal data class SharedStatisticsResult(
    val memberships: List<RemoteTeam> = emptyList(),
    val team: Team? = null,
    val groups: List<AuthorizedCups> = emptyList(),
    val cupIssue: String? = null,
    val message: String? = null,
)
