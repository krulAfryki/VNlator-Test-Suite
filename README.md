# VNlator test suite

The automatic compatibility test for [VNlator](https://github.com/krulAfryki/VNlator-Ludashi): it starts visual novels
one after another, plays them without a person, checks their movies and collects the logs.

> **Status:** only set up, no code yet. Up to build 86 the test mode is part of the app itself
> (`app/src/main/java/com/winlator/cmod/testlab` in the main repository). It moves here after a rework.

## Plan
- The whole suite lives in this repository and is built here with GitHub Actions.
- The app does not contain it; the app downloads it from this repository's releases when the user asks for it.
- Results go to the [compatibility list](https://github.com/krulAfryki/VNlator-Compatibility-list).

## Licence
GPL-3.0, like the main repository.
