# App Store listing

Entered by hand in App Store Connect. The **description is shared with F-Droid and Play**: there is
one text, `fastlane/metadata/android/nb-NO/full_description.txt`, so change it there and paste it
into every store. Only what App Store asks for and the others don't is written here. The listing is
Norwegian only, like the app (`iosApp/project.yml` declares it so).

## Text

| Field | Limit | Value |
|---|---|---|
| Name | 30 | Feltbok for Artsobservasjoner (plain "Feltbok" is taken; switch once it frees up) |
| Subtitle | 30 | Noter fugler kjapt i felt |
| Promotional text | 170 | `fastlane/metadata/android/nb-NO/short_description.txt` |
| Description | 4000 | `fastlane/metadata/android/nb-NO/full_description.txt` |
| Keywords | 100 | `fugl,fugler,fuglekikking,fugleobservasjoner,artsobs,ornitologi,rødliste,artsdatabanken,notatbok` |
| Support URL | | https://github.com/mortenfyhn/feltbok |
| Privacy policy URL | | https://github.com/mortenfyhn/feltbok/blob/master/PRIVACY.md |
| Copyright | | 2026 Morten F. Amundsen |

Keywords skip the words already in the name, which App Store indexes anyway.

## Screenshots

From `just screenshots-ios` (see `docs/release.md`), one set per display size App Store Connect
lists: `fastlane/screenshots/no/medium/` (iPhone Pro, 1206x2622) goes in "iPhone with Dynamic
Island (medium display)", which is required; `large/` (Pro Max, 1320x2868) is for the optional
large display slot, so the biggest iPhones get shots made for them. The app is iPhone-only, so no iPad set; iPhone Duo is optional until
apps build with the iOS 27.1 SDK. The header and search results artwork is optional too: search
results show the screenshots without it.

## Questionnaires

- **App Privacy:** Data Not Collected. The developer receives nothing, and what goes to
  Artsobservasjoner and OpenStreetMap (`PRIVACY.md`) only answers the request at hand.
- **Category:** Reference (secondary: Education).
- **Age rating:** none of the content applies, so 4+.
- **Price:** free.

## Notes for the reviewer

Leave "Sign-in required" off: the whole app can be tried without an account, through the text
export.

> Feltbok is a field notebook for birders in Norway. No account is needed to use it: tap + to add
> an observation (species, locality, count). "Eksporter" sends the observations to
> Artsobservasjoner.no, the Norwegian species-observation database, which needs the user's own
> account there: "Logg inn" shows Artsobservasjoner's own login page, and the app never sees the
> password. Without an account, "Eksporter som tekst" on the same screen copies the observations as
> text to paste into the site's import page. "Hent mine lokaliteter" uses the same login to fetch
> the user's private localities. Location is only used to suggest the nearest locality. The app is
> in Norwegian only.
