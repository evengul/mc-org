package app.mcorg.presentation.templated.legal

import app.mcorg.presentation.security.SessionPolicy
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.presentation.consts.AUTH_COOKIE
import app.mcorg.presentation.security.OAUTH_STATE_COOKIE
import app.mcorg.presentation.templated.dsl.SeamOwner
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.pageShell
import kotlinx.html.FlowContent
import kotlinx.html.a
import kotlinx.html.article
import kotlinx.html.code
import kotlinx.html.div
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.li
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.section
import kotlinx.html.ul

/**
 * What Seam stores, who sees it and how to delete it (MCO-662).
 *
 * Every statement here was checked against the code when it was written, and each section names
 * where. A change to what is stored, sent or kept is a change to this page, in the same PR. The
 * cookie names are read from their constants; `DeleteAccountIT` pins what deleting an account
 * removes. The rest is prose, so the comment above each section names the code it describes.
 */
const val PRIVACY_LAST_UPDATED = "8 December 2026"

/** The Axiom `mcorg` dataset's retention. Set in Axiom, not here: change both together (documentation/logging.md). */
const val LOG_RETENTION_DAYS = 30

/**
 * Built once for a signed-out visitor, the page being a constant and `/privacy` public and
 * unthrottled; a signed-in player's copy differs by the header's drawer alone, and is built per request.
 */
fun privacyPage(user: TokenProfile? = null): String = if (user == null) privacyHtml else renderPrivacyPage(user)

private val privacyHtml: String by lazy { renderPrivacyPage(null) }

private fun renderPrivacyPage(user: TokenProfile?): String = pageShell(pageTitle = "Privacy", user = user, indexable = true) {
    appHeader(user = user)
    main {
        container {
            article("legal-page") {
                pageHeading("Privacy")
                p("legal-page__updated") { +"Last updated $PRIVACY_LAST_UPDATED" }

                shortVersion()
                signIn()
                theMod()
                whoSees()
                uploads()
                sourceReports()
                whereItLives()
                cookies()
                logs()
                deleting()
                contact()
            }
        }
    }
}

private fun FlowContent.legalSection(title: String, anchor: String? = null, block: FlowContent.() -> Unit) {
    section("legal-page__section") {
        if (anchor != null) id = anchor
        h2("legal-page__heading") { +title }
        block()
    }
}

private fun FlowContent.shortVersion() = legalSection("The short version") {
    ul {
        li { +"Seam knows your Minecraft username and UUID. It never sees your email address or your Microsoft password." }
        li { +"What you put in a world (projects, tasks, tagged chests) is visible to that world's members, and to nobody else." }
        li { +"No adverts, no analytics, no tracking. Seam is a free hobby project and sells nothing." }
        li { +"You can delete your account from your profile page at any time." }
    }
}

// MinecraftSignInPipeline, CreateUserIfNotExistsStep, UpdateLastSignInStep, V2_53_0 (email dropped),
// V2_91_0 and PlayerHeads.kt (the active skin's URL and the head image made from it).
private fun FlowContent.signIn() = legalSection("When you sign in") {
    p {
        +"You sign in with your Microsoft account. Microsoft, Xbox Live and Minecraft's own services confirm who you are and hand Seam your "
        +"Minecraft profile. Seam keeps:"
    }
    ul {
        li { +"your Minecraft UUID and username, and the name you use inside each world (your username, unless a world admin changes it)" }
        li { +"when you first signed in and when you last did" }
        li {
            +"the web address of your active Minecraft skin, and a small picture of your skin's face made from it, shown beside your name. "
            +"Both are removed when you delete your account."
        }
        li { +"which worlds you belong to and your role in each" }
    }
    p {
        +"Seam does not ask Microsoft for your email address and does not store any Microsoft, Xbox or Minecraft token. "
        +"Those are used once, during sign-in, and thrown away."
    }
}

// ApiDtos.kt (the mod's wire contract), V2_67_0 / V2_69_0 / V2_68_0 / V2_80_0, ContainerSweep.kt.
private fun FlowContent.theMod() = legalSection("The Seam Notebook mod") {
    p { +"If you install the mod and link it to your account, it sends Seam:" }
    ul {
        li { +"the progress you record on a project's resources, and tasks you tick off" }
        li { +"the chests and other containers you tag: their dimension, coordinates, kind and which project they belong to" }
    }
    p {
        +"If a server runs the mod's reporter, the server reads the tagged containers and sends Seam how many of each item a project "
        +"needs is in them. In singleplayer the mod does this itself."
    }
    p {
        +"A tagged shulker box can be picked up and carried. To keep counting it, the reporter looks for it in the "
        +"inventories of players on the server, and sends Seam what is in the box and the UUID and username of the player "
        +"carrying it, whether or not they use Seam. The world's members see that name until the box is put down. "
        +"Nothing else is sent about players' inventories, and nothing about untagged containers, other blocks or chat."
    }
    p {
        +"Linking the mod creates a token that is stored on your computer, in the game folder. Seam keeps only a fingerprint of it, "
        +"so a copy of Seam's database cannot be used to act as you. You can unlink from the mod at any time."
    }
}

// RolePlugins.kt (WorldParticipantPlugin, IdeaCommentAuthorPlugin), IdeaAccess.kt + V2_97_0 idea_shared_with, DraftHandlers.kt, PublishIdeaToHubPipeline.kt,
// GetManagedUsersStep.kt, GetManagedWorldsStep.kt; event actorName (WorldMember display name, the mod's username).
private fun FlowContent.whoSees() = legalSection("Who can see what") {
    ul {
        li { +"A world's projects, resources, tasks and tagged containers are visible to its members only." }
        li {
            +"A design you share with the community is visible to everyone, signed in or not, along with its comments. "
            +"A design you share with a world is visible to that world's members. "
            +"Designs you have not shared are visible to you and to Seam's operator."
        }
        li {
            +"If a world admin connects a Discord channel, Seam posts updates about the world there: project and task names, "
            +"resource progress, and the name of whoever made the change: their in-world name, or their Minecraft username "
            +"for a change made from the mod. Anyone who can read that channel sees them."
        }
        li {
            +"Seam's operator can see the list of accounts (username, when they joined, when they last signed in) and the "
            +"list of worlds (name, Minecraft version, how many members and projects), and can open, edit, share or remove "
            +"designs and comments, to keep the service running and deal with abuse. The operator is not a member of your worlds "
            +"and cannot open them through Seam."
        }
    }
    p { +"Apart from this page and the designs shared with the community, nothing in Seam is visible to someone who is not signed in." }
}

// MCO-776 (stored_file, documentation/file-storage.md), MCO-780: V2_98_0__file_report.sql, FileReports.kt,
// ReportFileHandler.kt (contact optional, 200 characters, never logged; no address stored), scrub-fork.sql.
private fun FlowContent.uploads() = legalSection("Uploads and reporting a file", anchor = "uploads") {
    p {
        +"Upload what you made yourself, or what its maker already shared publicly, and link to where it came from. "
        +"When the maker offers a file behind a link of their own, such as their website or a Patreon, give the link instead of uploading the file. "
        +"Uploaded files are stored with Cloudflare and offered to whoever can see the design they belong to, "
        +"with its credit and source beside them."
    }
    p {
        +"Every file has a \"Report this file\" link, which works without signing in. A report hides the file at once, "
        +"and Seam's operator then restores it or removes it for good. Removing a file deletes it; the design stays listed "
        +"with its credit and source. This is also how a maker asks for their work to be taken down."
    }
    p {
        +"A report keeps the reason you chose and, if you give one, a way to reach you, and, if you are signed in, your account. "
        +"Only Seam's operator sees them. The way to reach you is deleted as soon as the report is dealt with, "
        +"and is never written to the logs. Your IP address is not stored with the report."
    }
}

// MCO-249: V2_113_0__source_report.sql, SourceReports.kt (note optional, 1000 characters, never
// logged, cleared on resolve; deleted with the account; no address stored).
private fun FlowContent.sourceReports() = legalSection("Reporting a wrong source", anchor = "source-reports") {
    p {
        +"When the plan picks a bad way to get an item, \"Report a wrong source\" sends Seam's operator that step of the plan: "
        +"the item, the source it chose and the others it could have, your world's Minecraft version and the choices made in the project. "
        +"The report also keeps your account, the project, what you said was wrong and, if you write one, your note."
    }
    p {
        +"Only Seam's operator sees a report. Your note is deleted once the report is dealt with, and is never written to the logs. "
        +"Deleting your account deletes your reports. Your IP address is not stored with them."
    }
}

// fly.toml (region fra), S3FileStore (R2 in production), Neon project region aws-eu-central-1, Axiom org mcorg (cloud.eu-central-1.aws), configuration.md, rate-limiting.md, WebhookDeliveryPoller.kt, Layout.kt (htmx).
// seam.gg is the seam-landing repo on GitHub Pages, not proxied by Cloudflare (no cf-ray; server: GitHub.com).
private fun FlowContent.whereItLives() = legalSection("Who else handles it") {
    p { +"Seam runs on a few services that hold or pass on data for it:" }
    ul {
        li { +"Fly.io runs the app, in Frankfurt." }
        li { +"Neon hosts the database, in Frankfurt." }
        li { +"Axiom keeps the app's logs, in Frankfurt (see Logs below)." }
        li { +"Cloudflare sits in front of app.seam.gg, stores uploaded files, and runs the small service that posts to Discord." }
        li { +"GitHub Pages serves seam.gg, the site that describes Seam." }
        li { +"Discord, only for a world whose admin has connected a channel." }
        li { +"Microsoft, Xbox Live and Minecraft's services, during sign-in." }
        li { +"jsDelivr serves one script the app's pages load, so your browser asks it for that file." }
    }
    p { +"Seam does not sell or share data with anyone else." }
}

// AuthConsts.kt, AddCookieStep.kt, SessionPolicy.kt, OAuthState.kt.
private fun FlowContent.cookies() = legalSection("Cookies") {
    p { +"Two, both needed to sign in. Neither is used for tracking." }
    ul {
        li {
            code { +AUTH_COOKIE }
            +" keeps you signed in. It expires after ${SessionPolicy.IDLE_TIMEOUT.toDays()} days without a visit, "
            +"and at the latest ${SessionPolicy.ABSOLUTE_CAP.toDays()} days after you signed in."
        }
        li {
            code { +OAUTH_STATE_COOKIE }
            +" protects the sign-in itself from forgery. It lasts 15 minutes and is removed once you are signed in."
        }
    }
}

// documentation/logging.md (incl. Retention: the Axiom dataset's retention), Monitoring.kt, EdgeOriginGate.kt, WebhookStore.kt (prune).
private fun FlowContent.logs() = legalSection("Logs") {
    p {
        +"The app's logs record which pages were requested and, around sign-in, your Minecraft username and UUID. "
        +"They do not record your email address, what you type into Seam, or your IP address. "
        +"They are kept for $LOG_RETENTION_DAYS days, then deleted."
    }
    p {
        +"Your IP address is used, in memory only, to stop one address from flooding the service. It is not written to the database."
    }
    p {
        +"A copy of each Discord update is kept until it is delivered, then for 7 days (30 if delivery failed, so it can be "
        +"looked into). If a channel stops accepting updates, the undelivered copies stay until the world's Discord "
        +"connection is removed or the world is deleted."
    }
}

// DeleteAccountPipeline.kt (incl. forgetAsCarrier) and every FK onto users; DeleteWorldPipeline.kt;
// webapp/scripts/scrub-fork.sql, run on every worktree and preview copy of the database.
private fun FlowContent.deleting() = legalSection("Deleting your data") {
    p {
        +"Deleting your account (Profile → Delete account) immediately removes your Minecraft profile, your memberships, your designs "
        +"and comments, your drafts, your mod links, and every world you are the only member of. A shulker box you are "
        +"carrying stops naming you."
    }
    p {
        +"A world that has other members is kept for them, with what you made in it: projects, tasks and tagged containers. "
        +"Your account is no longer linked to any of it. Some things already sent to other people keep your username: "
        +"a notification such as an invitation from you, copies of Discord updates (see Logs above), and updates "
        +"already posted to a Discord channel. Log lines written before you deleted your account keep your username "
        +"until they are deleted, at most $LOG_RETENTION_DAYS days later."
    }
    p {
        +"Deleting a world (world settings, owner only) removes everything in it: projects, tasks, tagged containers and their readings, "
        +"reporter tokens and Discord connections."
    }
    // Neon's restore window: history_retention_seconds = 21600 on the free plan (`neonctl projects get`).
    // A plan change changes this line.
    p {
        +"The database can be restored to any point in the last 6 hours, so deleted data is gone for good 6 hours after "
        +"you delete it. The copies of the database used to develop and test Seam hold only the operator's own data."
    }
}

private fun FlowContent.contact() = legalSection("Contact") {
    p {
        +"Seam is made and run by ${SeamOwner.NAME}. For anything about your data, including a request to delete it if you can no longer sign in, write to "
        a(href = "mailto:${SeamOwner.CONTACT_EMAIL}") { +SeamOwner.CONTACT_EMAIL }
        +"."
    }
    div("legal-page__note") {
        p { +"If you are under 18, it is a good idea to show this page to a parent or guardian. They can write to the same address." }
    }
}
