# Orlo Layout Test

This Apple Silicon preview applies Ardia upstream fixes
[#9539](https://github.com/ardia-browser/ardia/pull/9539) and
[#9544](https://github.com/ardia-browser/ardia/pull/9544).
It is ad-hoc signed, not notarized. The separate app identity gives this preview
its own default profile folder. Do not copy an existing browser's profile into it.

1. Extract the inner ZIP and launch `Orlo Layout Test.app`. Skip importing data and
   making it the default browser. Do not turn on sync.
2. On macOS 26, create two empty profiles, Private and Work, with different
   appearances. Open a couple of innocuous web tabs in each. Leave Liquid Glass on.
3. Switch both ways several times in the same window and confirm both profiles
   remain responsive. Try the same shortcut or gesture that triggered the crash.
4. If it quits, save the new macOS crash report for the test app. The preview
   does not need your logins or browsing history to run this check.
