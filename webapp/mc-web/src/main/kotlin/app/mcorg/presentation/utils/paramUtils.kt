package app.mcorg.presentation.utils

import io.ktor.server.application.ApplicationCall
import io.ktor.util.AttributeKey

fun ApplicationCall.setWorldId(id: Int) = setInt("WorldParam", id)
fun ApplicationCall.getWorldId(): Int = getInt("WorldParam")

fun ApplicationCall.setProjectId(id: Int) = setInt("ProjectParam", id)
fun ApplicationCall.getProjectId(): Int = getInt("ProjectParam")

fun ApplicationCall.setProjectProductionItemId(id: Int) = setInt("ProjectProductionItemParam", id)
fun ApplicationCall.getProjectProductionItemId(): Int = getInt("ProjectProductionItemParam")

fun ApplicationCall.setProjectProductionUseId(id: Int) = setInt("ProjectProductionUseParam", id)
fun ApplicationCall.getProjectProductionUseId(): Int = getInt("ProjectProductionUseParam")

fun ApplicationCall.setTaskId(id: Int) = setInt("TaskParam", id)
fun ApplicationCall.getTaskId(): Int = getInt("TaskParam")

fun ApplicationCall.setResourceGatheringId(id: Int) = setInt("ResourceGatheringParam", id)
fun ApplicationCall.getResourceGatheringId(): Int = getInt("ResourceGatheringParam")

fun ApplicationCall.setInviteId(id: Int) = setInt("InviteParam", id)
fun ApplicationCall.getInviteId(): Int = getInt("InviteParam")

fun ApplicationCall.setWorldMemberId(id: Int) = setInt("WorldMemberParam", id)
fun ApplicationCall.getWorldMemberId(): Int = getInt("WorldMemberParam")

fun ApplicationCall.setProjectDependencyId(id: Int) = setInt("ProjectDependencyParam", id)
fun ApplicationCall.getProjectDependencyId(): Int = getInt("ProjectDependencyParam")

fun ApplicationCall.setIdeaId(id: Int) = setInt("IdeaParam", id)
fun ApplicationCall.getIdeaId(): Int = getInt("IdeaParam")

fun ApplicationCall.setIdeaCommentId(id: Int) = setInt("IdeaCommentParam", id)
fun ApplicationCall.getIdeaCommentId(): Int = getInt("IdeaCommentParam")

private fun ApplicationCall.setInt(key: String, value: Int) = attributes.put(AttributeKey(key), value)
private fun ApplicationCall.getInt(key: String): Int = attributes[AttributeKey(key)]