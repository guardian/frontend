# Puzzle Page

## What is implemented

Puzzle Page is a generic page template for iframe-based Guardian puzzle types (sudoku, word
games, and trivia), rendered by dotcom-rendering (DCR). This repo (`frontend`) assembles a small amount of
per-instance data (title, requested date, and the API-resolved `gameUrl`) and POSTs it to DCR's
`/PuzzlePage` endpoint; DCR owns all layout, styling, and structural/rendering behaviour, including
reader-specific additions to the third-party iframe URL.

**Crosswords are not part of Puzzle Page.** They remain entirely on their own, separate
`/crosswords/*` routes and controllers (`CrosswordsController.scala`, `CrosswordPageController`,
etc.), untouched by any of this. This is a deliberate product decision.

### Public URL structure: nested under the hub, grouped, and dated

Per confirmed team direction, individual puzzle-page URLs are nested under the `/puzzles-and-games`
hub, grouped by public section (`logic-puzzles`, `word-games`, or `trivia-and-quizzes`), and always carry a real
`YYYY-MM-DD` date:

-   Hub (unchanged): `https://www.theguardian.com/puzzles-and-games/`
-   Sudoku: `https://www.theguardian.com/puzzles-and-games/logic-puzzles/sudoku-easy/2024-01-15`
    (and `sudoku-medium`, `sudoku-hard`, `sudoku-killer`)
-   Word wheel: `https://www.theguardian.com/puzzles-and-games/word-games/word-wheel/2024-01-15`
-   Wordiply: `https://www.theguardian.com/puzzles-and-games/word-games/wordiply/2024-01-15`
-   Film reveal: `https://www.theguardian.com/puzzles-and-games/trivia-and-quizzes/film-reveal/2024-01-15`
-   On the ball: `https://www.theguardian.com/puzzles-and-games/trivia-and-quizzes/on-the-ball/2024-01-15`

The **bare URL** for each game (no date segment, e.g.
`https://www.theguardian.com/puzzles-and-games/logic-puzzles/sudoku-easy`) is not itself a page -
it **redirects** (temporarily - see "Archive redirects" below) to that group's archive page, filtered
to this puzzle.

Each game's section segment (`logic-puzzles`/`word-games`/`trivia-and-quizzes`) is a **literal, hardcoded path segment** on
that game's own dedicated route/action - not a generic `:group`
wildcard. This is a natural consequence of every game having its own explicit route/action (see
"Code" below), and avoids ever routing a request for a group a given game doesn't actually belong
to.

### Current scope: 8 puzzles

Matching DCR's puzzle registry (the trivia games use DCR's `trivia` group):

| Public URL (dated)                                         | Controller action              | `slug` sent to DCR | Title sent to DCR |
| ---------------------------------------------------------- | ------------------------------ | ------------------ | ----------------- |
| `/puzzles-and-games/logic-puzzles/sudoku-easy/{date}`      | `renderSudoku("easy", date)`   | `sudoku-easy`      | Sudoku (easy)     |
| `/puzzles-and-games/logic-puzzles/sudoku-medium/{date}`    | `renderSudoku("medium", date)` | `sudoku-medium`    | Sudoku (medium)   |
| `/puzzles-and-games/logic-puzzles/sudoku-hard/{date}`      | `renderSudoku("hard", date)`   | `sudoku-hard`      | Sudoku (hard)     |
| `/puzzles-and-games/logic-puzzles/sudoku-killer/{date}`    | `renderSudoku("killer", date)` | `sudoku-killer`    | Killer sudoku     |
| `/puzzles-and-games/word-games/word-wheel/{date}`          | `renderWordWheel(date)`        | `word-wheel`       | Word wheel        |
| `/puzzles-and-games/word-games/wordiply/{date}`            | `renderWordiply(date)`         | `wordiply`         | Wordiply          |
| `/puzzles-and-games/trivia-and-quizzes/film-reveal/{date}` | `renderFilmReveal(date)`       | `film-reveal`      | Film reveal       |
| `/puzzles-and-games/trivia-and-quizzes/on-the-ball/{date}` | `renderOnTheBall(date)`        | `on-the-ball`      | On the ball       |

The PZLR games are behind `puzzles-pzlr-games` (see "PZLR games" below):

| Public URL (dated)                                                  | Controller action                         | `slug` sent to DCR      | Title sent to DCR       |
| ------------------------------------------------------------------- | ----------------------------------------- | ----------------------- | ----------------------- |
| `/puzzles-and-games/word-games/wordbox/{date}`                      | `renderWordbox(date)`                     | `wordbox`               | Wordbox                 |
| `/puzzles-and-games/logic-puzzles/colour-connect-easy/{date}`       | `renderColourConnect("easy", date)`       | `colour-connect-easy`   | Colour connect (easy)   |
| `/puzzles-and-games/logic-puzzles/colour-connect-medium/{date}`     | `renderColourConnect("medium", date)`     | `colour-connect-medium` | Colour connect (medium) |
| `/puzzles-and-games/logic-puzzles/colour-connect-hard/{date}`       | `renderColourConnect("hard", date)`       | `colour-connect-hard`   | Colour connect (hard)   |
| `/puzzles-and-games/trivia-and-quizzes/impostors/{date}`            | `renderImpostors(date)`                   | `impostors`             | Impostors               |

For all of them, frontend maps the slug to `puzzleType` and requests
`GET /game?puzzleType=...&date=YYYY-MM-DD` using `Configuration.puzzlesApi.baseUrl`
and the configured API key. The response is a single archive item (no envelope).
Its `gameUrl` becomes `instance.gameUrl`; DCR preserves its path, puzzle ID and provider
parameters, adding reader context after hydration. This server request is anonymous so
cached HTML never contains another reader's provider identity.

After hydration, signed-in readers request
`GET /puzzles-and-games/game/{slug}/{date}.json` with their Identity access token
in `Authorization: Bearer ...` via DCR's configured `ajaxUrl`. Frontend forwards that header and its server-side
API key to `GET /game`. The browser receives the API's game data with
`Cache-Control: no-store`; the endpoint also supports CORS preflights.
DCR waits for this response before loading the iframe and preserves its `uid`.
Signed-out readers use the anonymous URL already supplied in the page.

The AJAX router in `platform/router/files/router.conf` must forward the game JSON
path, including OPTIONS preflights, to applications before the generic JSON rules.
API errors retain their CORS and cache headers. Deploy the router rule and the
frontend endpoint before the DCR consumer. Responses
use frontend's standard `NoCache` headers (`private, no-store, no-cache`).

Missing games or absent game URLs return 404. Upstream failures and invalid responses
return an uncached 502. The existing `puzzles.api.url` configuration must point to the
new API deployment that serves `/game`, `/archive` and `/progress/query`.

Hub crossword cards, archive calendar/recent cards and their recommendation rails use
API `gameUrl` values directly, including dated Genius article URLs. They no longer look
up CAPI to construct crossword destinations. Other puzzle card destinations are unchanged.

### Code

-   `applications/app/controllers/PuzzlesPageController.scala`:
    -   `renderSudoku(variant, date)`/`renderSudokuJson(variant, date)` - the nested, dated Sudoku
        actions, backed by `sudokuVariantTitles` (variant -> title map).
    -   `renderWordWheel(date)`/`renderWordWheelJson(date)` - dedicated word wheel actions, hardcoding
        `WordWheelSlug`/`WordWheelTitle` internally.
    -   `renderWordiply(date)`/`renderWordiplyJson(date)` - dedicated wordiply actions.
    -   `renderFilmReveal(date)`/`renderFilmRevealJson(date)` and
        `renderOnTheBall(date)`/`renderOnTheBallJson(date)` - dedicated MovieGrid actions using
        the same API-backed rendering path.
    -   `redirectSudokuArchive(variant)`, `redirectWordWheelArchive()`, `redirectWordiplyArchive()` - the
        bare (dateless) archive-redirect actions (see "Archive redirects" below).
    -   All actions are deliberately named distinctly from this controller's other, pre-existing
        `renderPuzzles()`/`renderPuzzlesJson()` actions, which serve the unrelated Puzzles Hub/listing
        page.
-   `common/app/model/dotcomrendering/DotcomPuzzlePageRenderingDataModel.scala` -
    `DotcomPuzzlePageRenderingDataModel`/`PuzzlePageInstance`, the JSON contract sent to DCR (see field
    reference below).
-   `common/app/renderers/DotcomRenderingService.scala` - `getPuzzlePage` POSTs to
    `<articleBaseURL>/PuzzlePage`.
-   `common/app/staticpages/StaticPages.scala` - `dcrSimplePuzzlePage` builds the minimal `SimplePage`
    metadata used for each instance.
-   Routes (identical in `applications/conf/routes` and `dev-build/conf/routes`, under the
    `# Puzzle Page` comment, positioned right after the crossword routes and well ahead of the
    generic `IndexController` catch-all further down the file - Play resolves routes in file order,
    so this positioning is required for these paths to not fall through to the tag/section catch-all,
    exactly like `/crosswords/*` already relies on):

    ```
    GET /puzzles-and-games/logic-puzzles/sudoku-:variant/:date       -> PuzzlesPageController.renderSudoku       (variant constrained to easy|medium|hard|killer, date constrained to \d{4}-\d{2}-\d{2})
    GET /puzzles-and-games/logic-puzzles/sudoku-:variant/:date.json  -> PuzzlesPageController.renderSudokuJson
    GET /puzzles-and-games/logic-puzzles/sudoku-:variant             -> PuzzlesPageController.redirectSudokuArchive

    GET /puzzles-and-games/word-games/word-wheel/:date       -> PuzzlesPageController.renderWordWheel
    GET /puzzles-and-games/word-games/word-wheel/:date.json  -> PuzzlesPageController.renderWordWheelJson
    GET /puzzles-and-games/word-games/word-wheel             -> PuzzlesPageController.redirectWordWheelArchive

    GET /puzzles-and-games/word-games/wordiply/:date       -> PuzzlesPageController.renderWordiply
    GET /puzzles-and-games/word-games/wordiply/:date.json  -> PuzzlesPageController.renderWordiplyJson
    GET /puzzles-and-games/word-games/wordiply             -> PuzzlesPageController.redirectWordiplyArchive
    ```

### Access

All Puzzle Page actions (dated render actions and archive redirects alike), like the hub itself, are available to
every reader.

Three independent server-side A/B tests remain, all always on in local development:

- `puzzles-new-hub-v3` (`PuzzlesHubV3Experiment`): premium access.
- `puzzles-crosswords-maxi` (`MaxiCrosswordExperiment`): the Maxi crossword.
- `puzzles-pzlr-games` (`PzlrGamesExperiment`): the PZLR games.

All archive JSON endpoints and their CORS preflights remain ungated and uncached. DCR fetches these
through `config.page.ajaxUrl` to avoid the page-host CDN cache when refreshing a reader's progress.
Reader-specific progress is still resolved from the Authorization header.

### The date path segment

Every render action takes `date` as a real, always-present `yyyy-MM-dd` path segment, forwarded to
DCR as `instance.puzzleDate`. This supersedes an earlier `?date=` query-param mechanism (removed
entirely, along with the `java.time.LocalDate`-based "default to today" fallback) - the date is no
longer optional plumbing, it's a meaningful part of every puzzle-page URL, since users will navigate
here from a calendar for a specific day's puzzle.

The route validates the date's shape and the controller validates its calendar value
with `LocalDate.parse`. Impossible dates return 404 without calling the API. Valid dates
are looked up exactly as requested; publication availability is determined by `/game`.

### Archive redirects

Dateless game URLs return a temporary `302` redirect to
`/puzzles-and-games/{group}/archive?puzzle={slug}`, including Film reveal and On the ball.
Archives use the shared `PuzzlesArchiveBuilder` flow and do not inherit game sponsorship.

Maxi's hub card and crosswords archive require `puzzles-crosswords-maxi:variant` outside local
development, independently of V3 premium access. For internal testing, use
`/ab-tests/opt-in/puzzles-crosswords-maxi:variant` on the environment being tested. The hub card is
shown once the Puzzles API returns a playable `CROSSWORD_MAXI` archive entry. The direct
Maxi archive page must not be shared across experiment groups. Its calendar data
(`archive-data/archive-maxi/...`) is deliberately not gated: DCR fetches it on `ajaxUrl`, a different
domain on CODE and PROD, which never receives the reader's test participation, so gating it broke
month navigation. It is still sent uncached.

### PZLR games

Wordbox, Colour connect (easy, medium and hard) and Impostors require `puzzles-pzlr-games:variant` outside
local development. For internal testing, use `/ab-tests/opt-in/puzzles-pzlr-games:variant` on the
environment being tested. Outside the variant, their dated pages and their `.json` return 404
without calling the Puzzles API. Their slugs and API types live in `PzlrGames`.

Every PZLR page response, found or not, is sent with `Surrogate-Control: no-store`, so the CDN never
serves one test group's answer to the other.

The `/puzzles-and-games/game/{slug}/{date}.json` lookup is deliberately not gated. DCR calls it on
`ajaxUrl`, a different domain on CODE and PROD, so it never carries the reader's test participation:
gating it made every PZLR page show "Unable to load this puzzle". Like every other lookup, it is
uncached. The same goes for archive calendar data (`archive-data/{slug}/...`).

Outside the variant, `PzlrGames.withoutPzlr` removes their hub cards, archive links and any container
left empty, and their archive pages and dateless redirects return 404. They are left out of the sitemap,
and only recommended on their own pages. To launch, remove the experiment and that filter, and add them
to the other games' recommendations. Wordbox has no hub artwork yet.

### How to configure/add a new puzzle type

All per-slug presentation configuration (render mode and which UI chrome is enabled) lives
in DCR's `PuzzleConfig` registry, not in this repo - this repo does not duplicate that data. To onboard
a new **flat** (single-segment identity) iframe-based puzzle (like word-wheel/wordiply) on the
**frontend side**:

1. Pick the right group segment (`logic-puzzles` or `word-games`, matching the new puzzle's DCR
   `puzzleGroup`) and add a dedicated action set (`renderX(date)`/`renderXJson(date)`/
   `redirectXArchive()`) to `PuzzlesPageController`, hardcoding the new puzzle's slug and title as
   constants (mirroring `renderWordWheel`/`renderWordiply`) - do not add it to a shared generic
   map/action, since Play routing (and this repo's convention here) treats each puzzle as its own
   explicit route/action, exactly like each crossword type.
2. Add the corresponding routes (dated, dated `.json`, and bare/redirect) to both
   `applications/conf/routes` and `dev-build/conf/routes`, in the same position as the existing
   Puzzle Page routes (before the generic catch-all), using the same `$date<\d{4}-\d{2}-\d{2}>`
   constraint on the dated routes.
3. Coordinate with the DCR side to add a matching entry to DCR's `PuzzleConfig` registry for the same
   slug and group - this repo's change alone does nothing without a corresponding DCR-side registry
   entry.

A new puzzle with a **variant-style identity** (like Sudoku's variants) would instead need its own
dedicated action(s) taking the appropriate additional path segment(s), mirroring
`renderSudoku`/`renderSudokuJson` - this repo's internal naming/routes should always match the
public URL shape, not be flattened internally just because that's simpler.

Also register each new slug in `PuzzlesPageController.PuzzleTypesBySlug` and ensure the
Puzzles API supports that type in `/game`. The API owns provider URLs and puzzle IDs.

### Sponsorship

Configure web sponsorship in `applications/conf/puzzles-layout.json`, using edition IDs
`UK`, `US`, `AU`, `INT` or `EUR`. Each location takes the same sponsor object:

| Placement         | JSON location (AU example)                                            |
| ----------------- | --------------------------------------------------------------------- |
| Hub header        | `sponsorship.AU`                                                      |
| Directory section | `containers[].sponsorship.AU` on the relevant container               |
| Game category     | `gameSponsorship.word-games.AU` or `gameSponsorship.logic-puzzles.AU` |

Containers must be top-level `featured` or `standard` sections (including an omitted variant).
Nested, `ad` and `supporting` sponsorship is rejected; empty or disabled sections remain hidden.
Game categories cover Word wheel/Wordiply and the four Sudoku variants respectively; other
categories are rejected. Crosswords and archives are unchanged; apps sponsorship is configured
separately.

#### Sponsor format

Insert an object with this shape at the chosen location. Example URLs are placeholders, not a campaign.

```json
{
	"name": "Example sponsor",
	"label": "Supported by",
	"sponsorUri": "https://example.com",
	"aboutUri": "https://example.com/about",
	"logo": {
		"src": "https://example.com/logo.png",
		"darkSrc": "https://example.com/logo-dark.png",
		"aspectRatio": 2
	}
}
```

`name` and `label` must be non-empty; all URLs must be HTTPS. `aboutUri` and `logo.darkSrc` are
optional: omit unused values rather than supplying empty strings. `aspectRatio` is width/height
and must be positive; frontend generates dimensions with height 100 and rounded width
`aspectRatio * 100`. Branding is always sponsored. App-only layout fields are ignored.

#### Resolution and rollout

For each game category and edition:

| Hub sponsor | Explicit game sponsor | Game result  |
| ----------- | --------------------- | ------------ |
| No          | No                    | Unsponsored  |
| Yes         | No                    | Unsponsored  |
| No          | Yes                   | Game sponsor |
| Yes         | Yes                   | Hub sponsor  |

There is no fallback across editions or categories. Container sponsorship is independent.
The config-only provider resolves game branding without fetching hub cards or newsletters;
HTML and JSON use the same resolved `commercialProperties`. Raw configuration is not sent to DCR.
See [DCR's contract and rendering rules](https://github.com/guardian/dotcom-rendering/blob/main/dotcom-rendering/docs/puzzle-page.md#sponsorship)
for About links, dark logos and ad-free behaviour.

Merge and deploy the frontend/DCR sponsorship support before activating a campaign. Enable or
remove the relevant edition entries and deploy frontend, allowing for normal page caches.
There is no sponsorship-specific switch. Removing only the hub entry exposes any configured
game fallback; remove the explicit game entry to disable game sponsorship. Check all three
placements when removing a campaign. Never commit local demo sponsors.

### Local testing

Both servers must be running to see real HTML: DCR locally on `http://localhost:3030` (`make dev` in
the `dotcom-rendering` repo), and this repo on `http://localhost:9000` via `sbt` -> `project
dev-build` -> `run`, with `article-rendering.baseURL` pointed at `http://localhost:3030` (see
`docs/03-dev-howtos/14-override-default-configuration.md` for the `devOverrides` mechanism, and
`docs/01-start-here/01-installation-steps.md` for the `dev-build` local dev setup).

No experiment header is needed to view trivia.

The `.json` route variant returns the DCR rendering data without needing DCR itself to be reachable.

| Puzzle          | Dated URL (example date `2024-01-15`)                                            | Bare (archive-redirect) URL                                           |
| --------------- | -------------------------------------------------------------------------------- | --------------------------------------------------------------------- |
| Sudoku (easy)   | `http://localhost:9000/puzzles-and-games/logic-puzzles/sudoku-easy/2024-01-15`   | `http://localhost:9000/puzzles-and-games/logic-puzzles/sudoku-easy`   |
| Sudoku (medium) | `http://localhost:9000/puzzles-and-games/logic-puzzles/sudoku-medium/2024-01-15` | `http://localhost:9000/puzzles-and-games/logic-puzzles/sudoku-medium` |
| Sudoku (hard)   | `http://localhost:9000/puzzles-and-games/logic-puzzles/sudoku-hard/2024-01-15`   | `http://localhost:9000/puzzles-and-games/logic-puzzles/sudoku-hard`   |
| Killer sudoku   | `http://localhost:9000/puzzles-and-games/logic-puzzles/sudoku-killer/2024-01-15` | `http://localhost:9000/puzzles-and-games/logic-puzzles/sudoku-killer` |
| Word wheel      | `http://localhost:9000/puzzles-and-games/word-games/word-wheel/2024-01-15`       | `http://localhost:9000/puzzles-and-games/word-games/word-wheel`       |
| Wordiply        | `http://localhost:9000/puzzles-and-games/word-games/wordiply/2024-01-15`         | `http://localhost:9000/puzzles-and-games/word-games/wordiply`         |

The hub itself: `http://localhost:9000/puzzles-and-games`.

Bare URLs return a temporary redirect to the relevant `.../archive?puzzle=...` page.

### The DCR endpoint contract

This repo POSTs the following to DCR's `/PuzzlePage` endpoint:

| Field                  | Type    | Meaning                                                                                                                                                                                         |
| ---------------------- | ------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `id`                   | string  | The page's canonical content id. Not Puzzle-Page-specific.                                                                                                                                      |
| `slug`                 | string  | The puzzle type identifier DCR uses to look up its own `PuzzleConfig` entry (e.g. `"sudoku-easy"`, `"word-wheel"`). Always the flattened form, even for Sudoku.                                 |
| `webTitle`             | string  | The page's `<title>`/web title.                                                                                                                                                                 |
| `config`               | object  | The same shared config JSON object sent to every other DCR endpoint this repo calls. Not Puzzle-Page-specific.                                                                                  |
| `nav`                  | object  | The same shared navigation structure sent to other DCR endpoints. Not Puzzle-Page-specific.                                                                                                     |
| `pageFooter`           | object  | The same shared footer links structure sent to other DCR endpoints. Not Puzzle-Page-specific.                                                                                                   |
| `canonicalUrl`         | string  | The canonical URL for this page (e.g. `https://www.theguardian.com/puzzles-and-games/logic-puzzles/sudoku-easy/2024-01-15`).                                                                    |
| `editionId`            | string  | The edition (e.g. `UK`, `US`, `AU`) resolved from the request.                                                                                                                                  |
| `instance`             | object  | Per-instance data - see below.                                                                                                                                                                  |
| `isAdFreeUser`         | boolean | Whether the reader has an ad-free subscription. This suppresses ads, not sponsorship.                                                                                                           |
| `contributionsServiceUrl` | string | Base URL of the contributions service (`Configuration.contributionsService.url`), used by DCR for the header and banner reader revenue asks. Same field the Puzzles Hub and crossword contracts send. |
| `commercialProperties` | object  | Resolved sponsorship by edition ID, using the existing article branding shape. Empty when there is no explicit game sponsorship; DCR also accepts an omitted field for backwards compatibility. |

`instance` fields (`PuzzlePageInstance`):

| Field                     | Type              | Meaning                                                                                                                                                                                                                                              |
| ------------------------- | ----------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `title`                   | string            | Display title for the instance (e.g. `"Sudoku (easy)"`).                                                                                                                                                                                             |
| `puzzleDate`              | string, optional  | ISO date from the URL. DCR displays it and forwards it to the iframe context.                                                                                                                                                                        |
| `gameUrl`                 | string, optional  | Dated provider URL from the Puzzles API; required by the current page builder.                                                                                                                                                                       |
| `progressIdentity`        | object, optional  | API `puzzleId`, `puzzleType` and `publishDate`, used by DCR's MovieGrid progress adapter without deriving identity from the URL.                                                                                                                     |
| `requiresSubscription`    | boolean, optional | `true` when the puzzle is older than the free window (the last 7 days counting today are free, Europe/London; see `PuzzlesAccessPolicy`). Absent means free. Depends only on the puzzle date, never on the reader, so it is safe in the cached HTML. |
| `moreFromPuzzlesAndGames` | array             | Best-effort related puzzle cards; may be empty.                                                                                                                                                                                                      |
| `puzzlesSupporting`       | object, optional  | Useful links and an optional live newsletter.                                                                                                                                                                                                        |

## Open questions / known limitations

-   **Iframe-only by design.** Puzzle Page covers iframe-based puzzles only; crosswords are out of
    scope on product direction, not a gap to fill later.
-   **Public URLs belong to frontend.** Coordinate route changes to preserve existing links.
-   **Deeper technical open items (AmuseLabs archive URLs, the user-id/postMessage mechanism, etc.)
    are tracked on the DCR side**, in that repo's own equivalent consolidated Puzzle Page doc, not
    duplicated here - check the `dotcom-rendering` repo for the current location of that document.

## Premium puzzles access

Puzzles outside the last 7 days, counting today (Europe/London), need a Supporter Plus or Digital Pack subscription.
The Puzzles API owns that rule and is the authority. `PuzzlesAccessPolicy` repeats it only to give DCR a hint,
`instance.requiresSubscription`, in the cached page HTML (it is the same for every reader, so it can say that a puzzle
is premium, never who may play it). The hint lets free puzzles and signed out readers resolve with no request at all.
It must match the Puzzles API's `PUZZLE_FREE_WINDOW_DAYS` (7 by default): `PuzzlesAccessPolicyTest` and the Puzzles API
tests check the same boundary (6 days ago is free, 7 days ago is premium).

Whether a reader may play is answered by `GET /puzzles-and-games/access/<id>/<YYYY-MM-DD>`
(`PuzzlesAccessController`), uncached and CORS-enabled like the progress endpoints. The id and the date are path
parameters, not a query string, because query parameters are stripped by the CDN in CODE and PROD. The browser sends
the reader's own `Authorization` header. The controller:

-   answers 401 if there is no `Authorization` header, and 400 if the id is not `^[\w-]{1,256}$` or the date is not a
    calendar day as `YYYY-MM-DD`, without calling anything (the id goes into a URL path, so nothing else may reach it);
-   otherwise forwards the header, with the API key, to the Puzzles API
    (`GET /v1/game/{puzzleId}/access/{date}`, see `PuzzlesAccessApiClient`, 2 second timeout) and answers
    `{ "hasAccess": boolean }`;
-   answers 503 for **everything else**: a 401, 403 or 404 from the Puzzles API, a 5xx, a timeout, an invalid body. A
    failure to find out is never reported as "denied".

DCR treats any non-2xx answer as "could not find out" and falls back to what it knows about the reader. The date is
only used by the Puzzles API to find the puzzle from its id, and the decision is made from the puzzle's own publish
date, so a wrong date is a 404 (so a 503 here) and never a free puzzle.

The response is never cached (`NoCache`), and the Puzzles API requires `Authorization` for this endpoint, so nothing
here relies on any caching behaviour, including Fastly's, for correctness.
