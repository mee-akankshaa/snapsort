# SnapSort

**Point it at a messy folder of photos and it sorts them into category folders, on your own computer.** You can name the categories ("Food, Pets, Screenshots"), or leave it to the AI to pick a small set of sensible folders. You see the whole plan first, can rename, merge or drag images between folders, and only then click Apply. If you don't like the result, Undo puts every file back.

Built with **Java 21, Spring Boot 4 and Spring AI** (Google Gemini vision) and plain HTML, CSS and JavaScript. It's a portfolio project.

> **Project status**
> - **Live:** **[snapsort-us.onrender.com](https://snapsort-us.onrender.com)** (free Render instance: the first visit after a quiet spell takes about a minute to wake up).
> - **Phase 1:** complete. 118 server tests and 59 browser tests pass.
> - **Tried for real:** a folder of 40 mixed images sorted with the real Gemini key in both modes, in about 25 seconds each, using 5 AI requests (AI-chosen folders) or 4 (your own categories). Peak memory was 242 MB inside a 512 MB limit.
> - **Screenshots:** taken from that real run.

---

## Current status (December 2026)

**Working today, checked on the live site:**
- Choosing a folder, both sorting modes, review (rename, merge, drag), Apply and Undo. A 40-image folder was sorted on the live site with the real AI key in both modes, then undone, with all 13 browser checks passing.
- The sample-photo demo, on desktop and on a 390 px phone screen.
- Limits, error messages and the privacy note.
- Hosting: Render free plan in the **US (Oregon)** region. Gemini's free API refuses requests from Render's Singapore region ("User location is not supported"), so the app must stay in a supported region.
- **Old deployment:** an earlier copy in Singapore, `snapsort-r1q1.onrender.com`, is still running on purpose. Its sample demo works, but its AI sorting doesn't, for the region reason above. Use the US link.

### What's left before it can be called fully finished, and how

| # | What's left | Why it matters | How to finish it |
|---|---|---|---|
| 1 | **Check that each visitor gets their own daily limit on Render.** The visitor is recognised by the last `X-Forwarded-For` entry. A fake header can't dodge the limit (checked live), but it isn't yet proven that two different people never share one limit. | If Render's proxy hides the real address, every visitor would share one 300-image limit and the demo would say "limit reached" after a few users. | Open `/api/limits` from two different networks (e.g. home Wi-Fi and phone data) after sorting a few images on one. Both counts dropping means a shared limit: then read the visitor address from `CF-Connecting-IP` or `True-Client-IP` instead, in `SortController.visitorKey`, and add a test. |
| 2 | **Test on real Windows and macOS disks.** The file moves are tested in Chrome's private storage on Linux, and with a real run, but not yet on a Windows or Mac folder. | Windows has its own name rules and case-insensitive names; `move()` support differs between browser versions. | Run the sample set and one real folder in Chrome and Edge on Windows 11 and macOS, including a name collision (`a.jpg` already in the target folder) and Undo. |
| 3 | **Firefox and Safari check of the sample demo.** | The demo copies photos into the browser's private storage, which older Safari versions handle differently. | Open the live site in Firefox and Safari (desktop and iPhone) and click through the sample demo. If Safari fails, it already shows "couldn't set up the sample photos"; a fallback that shows the stored plan without copying files would fix it. |
| 4 | **Automatic deploys.** The Render service was created from the public repository URL, so a push to `main` does not redeploy. | Easy to forget a deploy after a fix. | Either click **Manual Deploy** after each push, or connect the GitHub account in Render (Settings → Build & Deploy) to turn on auto-deploy. |
| 5 | **One flaky browser test.** `progressKeepsUpdatingAfterARerender` sometimes fails in a full run and always passes alone. | A flaky test hides real failures. | Wait for the progress text to change instead of a fixed point in time, or remove it: nothing in the UI can re-render during Apply any more. |
| 6 | **The old Singapore deployment is still up.** | Someone with that link would see AI sorting fail. It costs nothing on the free plan. | Delete the `snapsort-r1q1` service in the Render dashboard (Settings → Delete Web Service) once nobody uses that link. |
| 7 | **Small known rough edges.** A double click on "Try sample photos" can start two copies; one receipt photo in the samples is only text, so the AI puts it in `Other`. | Cosmetic. | Disable the button while copying; swap that photo for a clearer CC0 receipt and rebuild `auto-result.json` with the `build-samples` profile. |

**Phase 2 ideas (not needed for "done"):** HEIC photos, sorting inside subfolders, a paid or self-hosted AI model for bigger folders, and keeping limits in a small store so they survive restarts.

---

## Screenshots

| Start | Privacy note before anything is sent |
|---|---|
| ![Start](docs/screenshots/01-start.png) | ![Privacy](docs/screenshots/02-privacy.png) |

| Your own categories | Looking at the images |
|---|---|
| ![Categories](docs/screenshots/03-categories.png) | ![Progress](docs/screenshots/04-progress.png) |

| Plan with AI-chosen folders | Plan with your own categories |
|---|---|
| ![Review, AI-chosen](docs/screenshots/05-review-auto.png) | ![Review, own categories](docs/screenshots/05-review-cats.png) |

| Apply (says what happens to file dates) | Done, with Undo |
|---|---|
| ![Apply notice](docs/screenshots/06-apply-notice.png) | ![Done](docs/screenshots/07-done-undo.png) |

| Sample-photo demo on a phone |
|---|
| <img src="docs/screenshots/08-mobile-sample.png" width="300" alt="Sample demo on mobile"> |

## What it does

1. **Choose a folder** (Chrome or Edge on a computer), or **try the sample photos** in any browser.
2. **Categories (optional).** Type them, comma-separated. Leave it empty and the AI decides 3 to 8 folders itself. Anything that fits nowhere goes to `Other`.
3. **AI looks at the images.** Only small previews are sent, never the originals and never the file names.
4. **Review the plan.** One column per folder. Rename a folder, rename it to another folder's name to merge them, or drag an image to another column (each image also has a "Move to…" menu for keyboard and touch).
5. **Apply.** Files move into the new subfolders inside the folder you chose, with a progress bar.
6. **Undo** puts every file back where it was, and removes the folders SnapSort made if they end up empty.

Nothing moves before you click Apply. Only images directly inside the chosen folder are sorted; existing subfolders are left alone.

## Tech stack, and why

| Part | Choice | Why |
|---|---|---|
| Server | Java 21, Spring Boot 4.2 | Same stack as my other projects. Stateless: no database, nothing stored. |
| AI | Spring AI 2.1 with Google Gemini (`gemini-flash-lite-latest`, vision) | Free tier, multimodal, structured JSON output. The model name is config. |
| Browser | Plain HTML, CSS, ES modules | No build step. The File System Access API does the real file work. |
| Tests | JUnit 5, AssertJ, Mockito, `@WebMvcTest`; Playwright | The AI is mocked in tests; file moves are tested against the browser's private file system. |
| Hosting | Docker (multi-stage, non-root), Render free plan | Same as BingeBoard. |

## How it works

```
Browser (vanilla JS)                         Spring Boot (stateless)                 Gemini
─────────────────────                        ─────────────────────────               ──────
showDirectoryPicker → list image files
make 384 px JPEG previews (canvas)
batches of up to 12 previews   ──POST──▶     /api/classify                   ──▶    vision model
  (ids like i0..i11, no file names)          limits, prompt, parse, validate         (JSON)
                                             /api/group (AI-chosen mode)     ◀──
plan in memory  ◀──────────── JSON ────
review: rename, merge, drag
Apply: move, or copy → check size → delete   (in the browser)
undo log (in the browser)
```

- **Your own categories:** each batch asks the model to pick one of your categories (or `Other`) per image, with a confidence. Below 0.5 the image goes to `Other`.
- **AI-chosen folders, two passes:** first every image gets a short label ("beach", "receipt", "dog"). Then one text-only request groups the distinct labels into 3 to 8 folders. That keeps folder names consistent across batches. If the model's reply is invalid, it is retried once, then each label becomes its own folder.
- **Every reply is checked on the server:** an id the model leaves out, or a category that isn't on your list, becomes `Other`; a reply that can't be parsed is retried once, then everything in that batch goes to `Other`. Folder names are cleaned the same way on the server and in the browser (no `/ \ : * ? " < > |`, no leading or trailing dots, at most 40 characters, Title Case, Windows device names like `CON` get " Files" added).
- **Safe moves:** if the browser can move the file directly it does, and checks the result. Otherwise it copies the bytes into the new folder, checks the size matches, and only then deletes the original. If any step fails, the partial copy is removed and the original stays. A name that's already taken becomes `name (1).jpg`.

### Main API

| Method | Path | What |
|---|---|---|
| `POST` | `/api/classify` | `{mode: "CATEGORIES" or "LABELS", categories, images: [{id, jpegBase64}]}` → `{items: [{id, value, confidence}], remainingToday}`. At most 12 images of 100 KB each. |
| `POST` | `/api/group` | `{labels: [{label, count}]}` → `{folders, labelToFolder}` |
| `GET` | `/api/limits` | `{remainingToday}` images for this visitor |
| `GET` | `/api/info` | model name, batch size, daily image cap, whether AI is configured |

Errors are problem JSON: 400 (bad request), 413 (body over 2 MB), 429 (limit, with `Retry-After` and a `kind`), 502 (AI failed), 503 (AI not configured).

## Privacy

- Only 384 px previews leave your computer. Your original files, and their names, never do.
- The server keeps nothing: no images, no results, no file names in the logs. Visitor IP addresses are held in memory only, to count the limits, and are forgotten on restart.
- **On Google's free tier, Google may use what is sent to improve its products.** The app says this and waits for you to continue before sending anything.
- The Gemini key lives only on the server (a Render environment variable, or a git-ignored `.env` locally).

## Limits

- **Per visitor:** 300 images and 40 AI requests a day, and 10 requests a minute. If the per-minute limit is hit mid-run, the app waits the few seconds it asks for (at most 60) and retries by itself. When the daily limit is reached: *"Daily demo limit reached. The sample photos still work, or run it locally with your own key."*
- **For everyone:** the server stops calling Gemini before its daily free quota (450 requests) runs out, and backs off when Gemini answers 429.
- **Request size:** at most 20 categories (each cut to 40 characters), and at most 300 distinct labels (60 characters each) for the grouping step.
- **Bigger folders:** if a folder has more images than you have left today, the first ones by name are sorted and the rest are left alone, and the app says so.
- **Limit reached mid-run:** nothing moves. You can Continue later, or apply what was already sorted (with your own categories).

## Challenges and how they were solved

| # | Challenge | Fix |
|---|---|---|
| 1 | **Moving a local file isn't reliably possible in the browser.** `move()` on user files is not available everywhere. | Feature-detect `move()` per file and verify the result. Otherwise copy, compare sizes, then delete the original. A failed step removes only a file this call created, so a file another program put there is never touched. |
| 2 | **Undo could be lost.** If the folder's permission went away in the middle of Apply, the code threw and the list of moved files was gone. | Apply always returns what moved, what failed and which folders it made, even when cleanup fails. Undo works from that list. |
| 3 | **One visitor could use up the shared free quota** by calling `/api/group` (no images, so no image cap). | A per-visitor cap of 40 AI requests a day on both endpoints, on top of the image cap and the global guard. |
| 4 | **The visitor limit could be dodged** by sending a fake `X-Forwarded-For` header. | The visitor key is the *last* entry, the one Render's proxy adds. The per-visitor table is bounded (least recently used visitors drop out), so it can't grow without limit. |
| 5 | **A huge retry delay from Gemini could crash the error handler.** | Delays are capped at 24 hours. |
| 6 | **AI-chosen folders came back as 2 folders, or with empty ones.** | Empty folders are dropped; fewer than 3 folders counts as an invalid reply (retry once, then one folder per label). |
| 7 | **After renaming a folder, Continue put newly sorted images into a new folder with the old name.** | The plan remembers which folder each AI category now lives in, through renames and merges. |
| 8 | **An unsaved rename was silently dropped on Apply.** | Apply is disabled while a rename is open, and editing is locked during Apply. |
| 9 | **Folder names that Windows refuses** (`CON`, `aux.photos`, names ending in a dot). | One shared cleaning rule in Java and JavaScript, with the same test table in both. |
| 10 | **Firefox, Safari and phones can't open a folder.** | A sample-photo demo with 36 CC0 photos. Its AI-chosen result was made once at build time with the same code, so it needs no AI call and works even when the daily quota is gone. "Apply" there works on a copy in the browser's private storage. |

## Limitations (honest list)

- Choosing a real folder needs **Chrome or Edge on a computer**. Other browsers and phones get the sample demo.
- When a file is copied (rather than moved), its **"date modified" becomes today**. The photo data, including the camera date in EXIF, is unchanged. Undo can't restore the old date.
- No HEIC, RAW or video. Those files are listed as skipped.
- Only images directly in the chosen folder are sorted, not subfolders.
- Limits are counted in server memory, so they reset when the free instance sleeps or restarts. Gemini's own quota is the final backstop.
- Undo lasts until you start over or close the tab.

## Run it

```bash
# 1. Put your Gemini key in a git-ignored .env file
echo "GEMINI_API_KEY=your-key" > .env

# 2. Run the app (Docker)
docker build -t snapsort .
docker run --rm -p 8080:8080 --env-file .env snapsort
# open http://localhost:8080 in Chrome or Edge

# 3. Tests (no key needed; the browser tests also need python3, which serves the static files)
./mvnw test
cd e2e && npm ci && npx playwright install chromium && npx playwright test
```

To rebuild the stored sample result (uses the key, 4 AI requests):
`./mvnw spring-boot:run -Dspring-boot.run.profiles=build-samples`

## Project layout

```
src/main/java/dev/akanksha/snapsort/
  ai/        ImageClassifier, LabelGrouper, prompts, JSON parsing
  config/    properties (limits, model), Gemini and clock wiring
  limits/    VisitorLimiter, QuotaGuard (per-visitor and global limits)
  sort/      FolderNames (shared cleaning rule)
  web/       SortController, InfoController, error handling, body-size filter
  tools/     SampleResultBuilder (build-samples profile only)
src/main/resources/static/
  js/        fsops.js (moves, undo), thumbs.js, api.js, planner.js, review.js, app.js
  samples/   36 CC0 photos, manifest.json, auto-result.json
e2e/         Playwright tests
```

## Credits

- Sample photos: 36 CC0 images from Wikimedia Commons. Every author and link is listed in [docs/sample-credits.md](docs/sample-credits.md).
- AI: Google Gemini through Spring AI.

Built by **Akanksha Dubey**.
