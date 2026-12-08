# Cross-sport UI standards

How a screen should look and behave in this app, whichever sport it is showing.

**Hockey is the reference.** Where two sports disagree, hockey wins — its measurements, its wording, its control
hierarchy, its gesture — and the other sport is changed to match. This is not a preference for age: hockey's screens
carry years of device review, and every disagreement resolved by averaging produces a third design that belongs to
neither. If a rule below is wrong, change the rule; do not diverge quietly in one league.

Sport-specific *content* is expected. Football groups a season by week and hockey by month; football has no points
column and no overtime-loss column; the number of divisions differs. Content follows the feed and the sport. Formula,
hooks are listed under [Where a sport may differ](#where-a-sport-may-differ).

---

## 1. Identity: a club or a game belongs to one league

- Every club is a `TeamKey(league, abbrev)` and every game is a league-qualified `GameId`. Ten abbreviations name a
  club in both leagues (`BUF`, `DET`, `CHI`, `MIN`, `CAR`, `COL`, `DAL`, `LA`, `NY`, `WAS`), so an abbreviation on its
  own is not an identity.
- Routes, cache keys, view-model keys and persisted records carry the league. A screen opened for one league never
  renders another league's data, and choosing a different league in the menu leaves a club or game page rather than
  relabelling it.
- A club's name, crest and colour come from its own league's payload. Never resolve a name through another league's
  table — see `TeamNames`.

## 2. Controls: one main choice, one second choice

A page with two levels of choice draws them differently, and always in this order:

| level | control | drawn as | sits |
| --- | --- | --- | --- |
| main choice | `TabChips` | filled chips, accent when chosen, 56 dp, 12 dp corner, `labelLarge` | at the bottom of the page, nearest the thumb |
| second choice | `SubNavigationRow` | outlined pills, accent outline and text when chosen, 48 dp, `labelMedium` | above the main choice |

Examples: standings — `Eastern / Western / League` as chips, the ranking choice as the sub-nav; football standings —
`Division / Conference / League` as chips, `AFC / NFC` as the sub-nav. A page that draws its main choice as the sub-nav
reads as though it has no main choice at all.

A third level (a filter inside a page, such as a season) belongs in the page's content, not in a third row of controls.

## 3. Gestures

- A horizontal swipe stays inside the screen it started on: dates on Scores, groupings on Standings, tabs on a club
  page. `NavSwipe.TURNS_PAGES` is the single switch; it is `false`.
- A screen that offers pages gives the gesture to a pager, with the same settle animation everywhere
  (`VIEW_SETTLE_MILLIS`).
- Nothing else may claim a horizontal drag it does not need. A sideways-scrolling table takes the gesture only when it
  genuinely overflows; otherwise it swallows the first part of the swipe and the page needs a longer drag than its
  neighbour. This was a real defect on football's standings.
- The visible highlight follows the page the gesture is *committing to*, not the one it has finished settling on;
  waiting for the settle makes the control lag the content by a third of a second.
- **A page turns on a 120 dp drag, in every sport.** That is the reach a reader actually uses; a pager that needs half
  a screen is broken even when it technically works. A drag that starts on a frozen column (a player's name, a club's
  name) belongs to the pager, so only the numbers may take a horizontal drag away from it.

## 4. Colour

The accent means one of two things, in every sport:

1. **what happens next** — the next game, the live game, the selected control;
2. **a standing-relevant value** — hockey's points, a playoff cut line, the season label.

It never means "you won". A completed game's result is ordinary text, and a win is not painted: hockey does not accent
wins, so football no longer does either.

Everything else is `onSurface`, `onSurfaceVariant` or an outline. A page that paints more than the rule above is
pattern, not information.

## 5. Type and density

Both sports use the same scale for the same job:

| job | style |
| --- | --- |
| club name on its card | `headlineSmall`, bold |
| page title beside the back control | `titleSmall`, bold |
| club record | `bodyMedium`, `Medium` |
| schedule matchup ("vs Dolphins") | `bodyLarge`, `Medium` |
| row label (date, week) | `labelMedium` / `labelSmall` |
| control label | `labelLarge` (chips), `labelMedium` (sub-nav) |
| failure sentence | `bodyMedium` |
| player name in a stat table | `bodyMedium`, first initial and surname |
| a club's own number in a comparison card | `bodyMedium` bold, 46 dp column |

Densities that were measured and settled: a club card crest is 56 dp, a schedule-row crest 32 dp, a standings crest
34 dp; a schedule row is 12/8 padding inside 16/8 list content, with a fixed label column for the date or week.
Football's roster followed hockey's 40 dp photo for the same reason: the row leads with the person, not with a number.

## 6. Rows

A schedule row: label column, opponent crest, the club's own word for its opponent ("vs Dolphins" / "at Texans"),
then the trailing content — a result on a finished game, a day and time on an upcoming one, with `Next` in the accent
above the time for the next game. Hockey and football both use `ClubScheduleRow`; hockey's own list keeps its month
headings and taps, which is the anatomy football now shares.

**A standings row is measured once, not per sport.** Rank gutter 18 dp, crest 34 dp, 6 dp after the rank, 8 dp before the
name, and the figures in `bodyMedium` monospace with the decisive column (points, percentage) in the accent and bold.

**When the columns do not fit, the figures scroll behind a frozen club.** Rank, crest and name stay put in a 150 dp
column; the figures and their headers share one sideways scroll, so a header never drifts from its column. The cushion
between figures is not negotiable — squashing eight columns into a 360 dp phone is what made them unreadable — so a sport
with more columns scrolls rather than squeezes. The frozen half is also the gesture half: a horizontal drag that starts
on the club turns the page, and only a drag that starts on the figures scrolls them.

**A page slid in is drawn in its own right.** A neighbouring page is composed while the gesture is in flight, so it must
answer in its own tab *and* its own conference from what has already been read. A page that borrows the selected
conference draws the outgoing table and then repaints - a flicker the eye reads as a bug even though both screens are
correct on their own.

**A standings pager walks one axis, and the conference is on it.** Every (mode, conference) pair is a page, in mode order,
with the league last: division for each conference, conference for each, then league. Swiping at the conference table moves
AFC to NFC; the strips are shortcuts across the same list, never a second axis, so no choice is reachable by tap alone.

**A player is named by first initial and surname** — `T. Shough`, `C. Talbot` — because that is the form hockey's feed
states and a full first name buys nothing while costing the room its numbers need. A feed that prints full names is
abbreviated in the adapter, never by shrinking type or truncating the row; a player the feed gives without a surname is
printed exactly as stated. Leaders follow the same rule, taking the feed's own `shortName` where it sends one.

**One player-stat table serves both sports.** The group word (`FORWARDS`, `PASSING`) is the first cell of the table's
header row, sitting in the name column; the name column is a fixed 136 dp carrying the player's photo, with initials
standing in until it loads; the stat columns are 42 dp and are the only thing that scrolls. A sport does not get its own
table, its own column width or its own heading treatment — football's first attempt did all three and read as a different
component. If a sport's labels genuinely cannot fit, the shared table changes for both sports.

Crests scale with their job, not with the sport: 38 dp in a game hero, 30 dp beside a card heading, 26 dp beside a row
that names one player. Two sports drawing one club's face at 24 and 26 dp is how a reader starts to suspect the pages
were built twice.

A stats row is one line: the label takes the row and the figure sits in a fixed value column. A feed's derived figure —
"per game", a percentage of a percentage — does not earn a second line; where the feed states such a number it also
states it as its own stat, and doubling the height of some rows and not others makes the table read as broken.

A section is a card, not a gap: each group of rows sits in its own rounded surface with a bold heading and a divider, so
a boundary is a shape the eye can find while scrolling.

**Every card is `SectionCard`.** One surface, one heading treatment (uppercase `labelLarge`, semibold, 0.6 sp tracking,
14 dp padding, 14 dp radius), one failure line, one retry. A sport does not draw its own card wrapper: football had a
private `GameSection` that matched these numbers exactly, which is precisely why nobody noticed it was a second
implementation waiting to drift.

**One comparison card serves both sports.** `ComparisonRows` takes the two abbreviations and a list of rows — label, the
club's own printed number each side, and the magnitudes the bar is drawn from when the two numbers can be weighed
against each other. Each club's number column is 46 dp, the label sits between them uppercased, and a row draws a bar
only when both sides state a comparable number: a `8-17` or a `31:35` prints as stated and draws nothing, because a bar
would claim a share the number does not have.

A list is grouped by the sport's own unit — months for hockey, weeks for football — and each group opens with a heading
in `titleSmall` bold.

## 7. Content rules

- **Names come from the feed.** If the payload states the club, use it; if it states nothing, print the abbreviation.
  Never fill a gap from another league's table (the bug that printed "Red Wings" on a football page).
- **Absence is stated, not invented.** A missing score, status, jersey number or venue prints nothing rather than a
  zero or a dash. A stated `0` is real and is printed.
- **A game page is a stack of sections, never one wall of numbers, and the stack is the same order in every sport:**
  the quarter/period grid (crest, club, one column per period, `T`), then the comparison card, then the scoring
  timeline led by the scoring club's crest, then that sport's own middle cards, then game info last. A comparison row is
  a number pair with a bar; a bar is drawn only when both sides state a number, never zero-filled to fake one.
- **A card carries one name across sports.** The comparison card is "Game stats" in both; the timeline is "Scoring
  summary" in both; only the sport's own unit changes the word ("Scoring by quarter", "Scoring by period"). Two sports
  giving one card two names teaches a reader that the pages are different products.
- **A game page ends with the game's own facts.** The last card states the venue as building · city and the way to
  watch, home market last and at most three networks. It is absent entirely when the feed states neither — a finished
  game's broadcast list comes back empty, and an empty "Where to watch" row would read as a game nobody carried.
  The card's three labels ("Game info", "Venue", "Where to watch") live in one shared string file and are never spelled
  out in a page: a stadium is a venue in every sport, and the wording is set once for both.
- **A club's own page names the club once.** On a club's destination inside a game detail the hero prints the nickname
  without the place, because the card heading (`Saints Player Stats`) and the pill already identify it; the game page
  itself still prints place over name for both clubs.
- **A scoreboard names its clubs; a table may code them.** The hero row of a game page prints the club's place over its
  name ("BUFFALO" over "Bills"), never its three-letter code, and never a truncated name. A code belongs in a column
  heading or a dense row where a reader is comparing numbers, not where the page introduces the two clubs.
- **A club's header states the club's standing.** Under the record the header prints where the club stands in its
  competition, in the client's own vocabulary for that competition ("1st in the AFC", "2nd in Atlantic"), counted in the
  order the sport reads its table — playoff-seed order in football, not the record order the feed writes. A standing the
  tables do not state is not printed at all; the season year or points total stays beside the record as its accent.
- **A player's page is tabs, not a scroll.** A player page is a header and a pager of tabs — season, game log, then who
  he is — with the tab bar under the pager and its selection following the drag, so one swipe moves one tab. A
  sport that has no season-by-season career on its feed shows no career tab rather than an empty one. Identity facts
  (position, number, height, weight, age, college, experience) belong in the info tab's rows, not as a paragraph under
  the name: the header names the player, the info card describes him.
- **Wording is one dialect:** American spellings ("color", "center", "favorites"); "vs" and "at" for home and away;
  scores larger number first only when the winner's score is being read (`W 36–31`, never `31–36` for the winner).

## 8. States

Every data surface answers the same four questions with the same furniture:

- **loading** — the page's own empty text, not a spinner over old content;
- **empty** — a sentence saying so (`Couldn't load…` is *not* empty);
- **failed** — `LoadFailure`: a `bodyMedium` sentence and the shared filled `RetryButton`, 16 dp outside, 8 dp between;
- **stale** — `StaleBanner` above the content, keeping the content visible.

A page never invents a third retry control. If a screen needs retry, it uses `RetryButton`.

The app reopens where the reader left it: the league, the tab, and any club, game or player page are one stored
location, written on every change and read once at launch. A page that was left is not reopened — backing out of a
detail page stores the tab with no page. A stored value this build does not recognise is ignored rather than navigated
to, and a notification tap always outranks the stored location.

## 9. Proof

A visual or behavioural rule is only kept if something fails when it is broken:

- **Golden screenshots** for every changed surface, both themes, at the matrix's 320 dp width (and 360 dp for the
  football table, the narrowest width the layout promises). Unrelated goldens must not move; if hockey's screenshots
  move when football changed, the shared component is wrong.
- **Semantic tags** on every control the suite queries, prefixed by surface (`nfl.standings.tab`, `team.schedule`).
- **A mutation per rule** — revert the rule, watch the named test fail, restore. A rule without a mutation is a
  preference, not a standard.
- **The same test in both sports for a shared behaviour.** A rule proved only on the newer sport is a rule the older one
  is exempt from; the 120 dp page turn was held against football alone until hockey was made to prove it too.
- The full gate (`spotlessCheck lint testDebugUnitTest :app:assembleDebug`) runs on the exact tree that is pushed.

## Where a sport may differ

Only where the sport or its feed genuinely differs:

- **grouping unit** — month (hockey) vs week (football); a bye is a row in football and does not exist in hockey;
- **columns** — football has `W L T PCT PF PA DIFF STRK`; hockey has `GP W L OTL PTS`;
- **season vocabulary** — preseason, regular season, playoffs, a past season;
- **shapes of a game** — periods and a clock for hockey, quarters and a play clock for football;
- **absence of a concept** — football has no standing places in its payload, so the club header shows none rather
  than inventing them.

Everything else — geometry, type, colour meaning, control hierarchy, gesture, wording, failure treatment — is shared,
and hockey decides it.

## Adding a sport

Hockey is the visual reference. A new sport is changed to match hockey, never the reverse; a change that moves an
existing hockey screenshot is a shared component that was extended wrongly, not a new-sport decision.

- **Crest slots are shared constants per screen.** A new sport uses the existing slot (44 dp in the game summaries and
  scores rows, for example) and never introduces a slot size of its own. The slot, the circle and the abbreviation-badge
  fallback are the same in every league.
- **Visible crest size is normalised in one per-league place.** Football's real artwork covers a median 0.40 of a 44 dp
  slot's area and hockey's 0.22, so football's artwork is drawn at `sqrt(0.22 / 0.40) ≈ 0.74` and hockey stays at 1.0 —
  see `CrestArtwork.of(league)` in `app/.../ui/common/CrestArtwork.kt`. A new league measures its own clubs' ink-area
  share, takes the median and gets `sqrt(0.22 / median)`, capped so no mark is cut by the circle. Record the method and
  numbers in that one place, and verify by eye with real artwork on a device: the screenshot matrix draws abbreviations,
  so it cannot show this.
- **Reuse the shared row and placement components.** The crest in a scoring row sits in `CrestGutter`
  (`app/.../ui/detail/PeriodBlock.kt`), which reports zero height and is offset onto the sentence's first line. A new
  sport's summary uses that mechanism instead of drawing its own row geometry.
- **Per-league numbers live in `LeagueTiming.of(league)`** (`domain/.../policy/LeagueTiming.kt`). Numbers the new
  sport's plan does not state are hockey's; new numbers are ruled by the maintainer, not averaged in.
- **Persisted keys are league-qualified, hockey keeps its bare keys.** Ledger, watch and alert keys carry the league
  prefix (`nfl:<eventId>`), and hockey's existing strings are never renamed — see `docs/nfl-plan.md` Stage 2
  (league-qualified identity) and the preferences prefix rule.
- **Alert copy is per league, channels are shared.** Strings (`strings_notify.xml`, the football alert sheet) may name
  the sport's own events; the notification channels and the delivery path are one implementation.
- **Screenshots are additive.** A new sport adds `<league>-*` files under `app/src/test/screenshots/matrix/` and must
  not modify a hockey image; a changed hockey golden in a new-sport change is a defect.
- **Network hosts stay inside the league's existing sources.** A new sport adds only the hosts its own feed already
  authorises, in its own client and allowlist; never widen another league's client to reach them
  (`docs/nfl-sources.md`, `NetworkHostAuditTest`).

---

If a shared component cannot express the sport, change the component for both sports rather than forking it.
