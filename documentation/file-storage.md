# File storage

Where the bytes of files users upload live: a design's image (MCO-441) and the `.litematic`
files a design was built from (MCO-455). Decided in MCO-776, December 2026.

## The decision

**Cloudflare R2, read by the browser straight from the bucket through signed URLs.** The app
never serves a file's bytes.

| Environment | Bucket | Where it runs |
| --- | --- | --- |
| Production | R2 `seam-files` | Cloudflare |
| PR previews | R2 `seam-files-preview` | Cloudflare, its own token |
| Local, worktrees, cloud sessions | Garage `seam-local` | `docker-compose-local.yaml`, started by `start-db.sh` |
| `database` test tier | Garage `seam-test` | Testcontainers (`GarageContainer`) |

Every environment uses the same S3 client (`S3FileStore`), so the code a test runs is the code
production runs.

**Forked databases point at bytes they do not have.** A preview's and a worktree's Neon branch is a
fork of production, so it carries production's `stored_file` rows, while their bytes are in
`seam-files` only. In a preview or worktree those files read as missing (a broken image, a 404
download). That is deliberate: neither environment holds production's keys. A feature that shows
files must render a missing one gracefully. Deleting such a row there removes nothing from
production.

**The preview bucket is cleaned by R2, not by `cleanup-dev.yml`.** A lifecycle rule on
`seam-files-preview` expires objects after 30 days, so preview uploads cannot grow into the free
tier the production bucket shares. Garage rather than MinIO because MinIO's open-source edition is no longer
maintained.

### Why the app never serves the bytes

Production runs on one Fly machine with one shared CPU, and Ktor answers every request on one
call thread (MCO-602). A route that streams a file holds that thread for as long as the transfer
takes. A list of designs with twenty thumbnails would be twenty such requests in a row, and every
other request would wait behind them.

### How a file reaches the browser

The route that renders a page has already decided whether the viewer may see the design. It puts
`FileStorage.signedUrl(file)` in the HTML. The browser fetches from R2 directly. Signing is a
local HMAC computation: it makes no network call and touches no database.

- **Stable URLs.** A URL is signed as of the start of the current hour and is valid for two
  hours. Every render within one hour hands out the same URL, so the browser's cache holds
  (`Cache-Control: private, max-age=3600` is stored with each object).
- **What the URL does not check.** Anyone holding the URL can read the file until it expires,
  between one and two hours. That is the price of not having a route of its own. A route that
  checked visibility and then redirected would cost one request on the call thread and one
  database read per image.
- **Downloads.** `signedUrl(file, downloadAs = "name.litematic")` makes the browser save the file
  instead of showing it.
- **Rate limiting.** The signed-out reads are the public pages themselves (MCO-691), and the
  limits belong on those routes. The bucket adds nothing to rate-limit.

### Reported files (MCO-780)

Every file has a status on its `stored_file` row: `OFFERED`, `HIDDEN` or `REMOVED`.
`FileStorage.signedUrl` returns null for anything not `OFFERED`, and it is the only way a file
reaches HTML. So a report takes a file off every page at once, and no feature that shows files
needs to know reports exist. A null is drawn as no image, or as a download that says the file was
removed. `StoredFile.status` has no default, so a query that builds a `StoredFile` without reading
it does not compile; build rows with `toStoredFile()`.

- **Report.** `/files/report`, signed in or not, rate limited per address (rate-limiting.md). It
  inserts a `file_report` row and sets the file `HIDDEN` in one statement. The bytes stay, so a
  mistaken report costs nothing. The link beside a file is `reportFileLink(file)`.
- **Restore.** From the admin page: the file is `OFFERED` again.
- **Remove.** From the admin page: the bytes are deleted, then the row is set `REMOVED`. The row
  stays, so the feature that linked the file still knows it existed and can say it was removed.
- **Review.** `FileStorage.signedUrlForReview` signs a hidden file for the admin queue. Nothing else
  calls it.
- Resolving a report clears its contact (privacy page, "Uploads and reporting a file").

**Hiding is not instant for someone who already has the URL.** A URL handed out before the report
stays valid until it expires (one to two hours), and a browser may keep its cached copy for an
hour. Hiding stops new URLs; only Remove makes the bytes unreadable at once. A route that checked
the status on every read would close the gap, at the cost this page's decision avoids.

### Uploads

Uploads still pass through the app, because the type check needs the bytes:

- **Size.** Capped per kind (`FileKind.maxBytes`: 5 MB for images, 8 MB for schematics). The
  route caps the body before buffering it with `limitFileUploads(kind)` (`UploadLimitPlugin`).
  `StoreFileStep` checks the size again.
- **Type.** The type is read from the bytes and never from the declared header or the file name.
  Images must be PNG, JPEG or WebP. A schematic must be gzip whose content starts with an NBT
  compound. The detected type is what is stored and what the bucket serves.
- **Off the call thread.** The PUT to the bucket runs on `Dispatchers.IO`.
- **Order.** The bytes are written first, then the `stored_file` row. If the row cannot be
  written, the bytes are removed. Deleting goes the other way round: bytes first, then the row.
  A failure in between therefore leaves a row whose delete can be retried, never bytes that
  nothing points at.

Object keys are `files/<stored_file.id>`. The id is a random UUID, so no key is ever built from
user input.

### The page's Content-Security-Policy

`img-src` names the bucket endpoint's origin (`contentSecurityPolicy` in `HTTP.kt`), and only that
one: without it the browser refuses every signed URL a page renders. A file that is not an image
(a schematic download) is a navigation, which the policy does not cover.

### Design images (MCO-645)

A design carries a headpiece, the image the Designs card shows, and a gallery after it, up to
`MAX_DESIGN_IMAGES` in all (`idea_image`, ordered by `position`; the first is the headpiece).

- **The original is not kept.** The upload is checked with `FileKind.IMAGE.refusalFor` (the same
  check `StoreFileStep` makes), then scaled by `DesignImageScaler` to two sizes, and both are
  stored with `StoreFileStep`: a page size, at most 1600 px on its long side, and a 176 px square
  for the card (88 CSS px at 2x, centre-cropped). JPEG, or PNG when the image has transparency.
- **WebP** is read by TwelveMonkeys' `imageio-webp`, which registers itself with ImageIO; the JDK
  reads PNG and JPEG only. Nothing is ever written as WebP.
- **Off the call thread, one at a time.** Scaling runs on `ImageScalingDispatcher`
  (`Dispatchers.Default`, parallelism 1), and the header's pixel count is checked before any pixel
  is decoded, so a small file claiming 20,000 × 20,000 is refused without 1.6 GB of raster.
- **Reported images (MCO-780).** An image is shown only while both its files are `OFFERED`, and
  every URL comes from `FileStorage.signedUrl(StoredFile)`. The report link sits beside the page
  size, so a report on it takes the card's thumbnail down too. Its owner sees a sentence in the
  image's place, and can still replace or remove it.
- **Removing an image deletes both files**, after the row. So does deleting the design: the file
  ids are read first, since the delete cascades to the rows.
- **Images change at once**, through `/designs/{id}/images`, not with the form's Save; a design
  that has not been saved yet has nowhere to put one, and its form says so.

### Design schematics (MCO-455)

A design keeps the `.litematic` files it was built from (`idea_litematic`, in the order the form
lists them), and its page offers each one for download, the credit, the source and
`reportFileLink` beside it.

- **Kept when dropped.** The form's upload already parses the files for their materials. Once they
  parse, `StageSchematicsStep` stores them, and the form lists their ids. Save links the files the
  form still lists (`SaveDesignSchematicsStep`). A listed id is kept only when it is a schematic the
  saver dropped and no design links yet, or one this design already has; a forged id finds nothing.
- **Never saved.** A dropped file no design links is swept a day later, by the next upload
  (`SweepUnsavedSchematicsStep`, bytes first, then the row). There is no timer: an idle app must not
  wake the database. One player may hold at most `MAX_UNSAVED_SCHEMATICS` unsaved drops, since the
  upload is open to every signed-in player.
- **Distinct, not merged.** Each file is its own row, named as uploaded and downloaded under that
  name (`signedUrl(file, downloadAs = …)`). A file dropped on a build-time variant records the
  variant's name.
- **The source decides, not the credit.** Every design has a Source, one link to the post it came
  from. A file that was already public, such as a Discord attachment, is re-hosted, unknown author
  included. When the maker offers the file behind a link of their own (`files_at_source`), Seam
  keeps that link and deletes the dropped file on Save. Sharing a design not credited "I did" needs
  a source (`SharingNeed.SOURCE`); saving never does. `/designs?source=missing` lists the shared
  designs without one, and the library's search matches a pasted source link.
- **Removed from the form, or the design deleted:** the row goes first, then the file.

### Cost

R2's free tier covers 10 GB-month of storage, 1 million writes and 10 million reads a month.
Egress is free. With images capped at 5 MB and schematics usually far below their 8 MB cap, Seam
stays in the free tier for thousands of designs.

## Rejected

**Postgres `bytea`.** It would mean one store and Neon backups for free. But every worktree's Neon
branch forks the database, so the images would bloat every fork. The bytes would also have to be
served by the app, on the one call thread.

**A Fly volume, as the primary store or as a cache in front of R2.** The cost is small
($0.15/GB a month), and that is not the problem:

- A cache on disk is still served by Ktor, so it holds the call thread exactly as `bytea` would.
  Any cache belongs in the browser or at Cloudflare's edge, never on the machine.
- A volume sits on one physical server and is not replicated. Fly's own docs say a single machine
  with a single volume is at risk of downtime and data loss, and has downtime on every deploy.
- "Disk first, backed up to R2" gives two sources of truth, and the durability would come from R2
  anyway.

**A public bucket on a custom domain.** Cloudflare's CDN would cache it, but every file would be
readable by anyone who has its key, and R2 presigned URLs do not work on custom domains. This is
worth revisiting for public designs only, if measurements ever show that reads from R2 are slow.
