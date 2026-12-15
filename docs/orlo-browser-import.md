# Import from another browser

On desktop, open **Settings → General → Import → Import from another browser**,
choose a detected browser and select the data to bring over. The importer adds
data to the chosen Volta profile; it does not replace the source browser's profile.
Volta also offers Ardia in the first-run browser picker and moves it to the
found browsers when its profile scan finds importable data.

| Source | Available route |
| --- | --- |
| Ardia | Local desktop profile: bookmarks, Chromium history, open web tabs, pinned tabs, sidebar folders, and Space colors when present. Preset colors are preserved; custom Space backgrounds keep their gradient colors and direction on an opaque background. Other theme settings are not copied. Source passwords, cookies, site sessions, extensions, and settings are not copied by this route. |
| Arc | Direct on macOS and Windows when its local desktop profile is available; its existing importer can read spaces and pinned tabs where supported. |
| Chrome | Direct from a detected local desktop profile. |
| Safari | Direct or from a Safari ZIP export on macOS. If you are switching operating systems, export bookmarks to HTML on your Mac and import the file on the destination. |
| Firefox | Direct from a detected local desktop profile. |
| Opera | Direct from the standard macOS, Windows, or Linux profile. |

The browser and profile determine which categories the dialog offers. A bookmarks
HTML file is the fallback when direct profile discovery is unavailable. Cookie or
password transfers on the inherited import routes depend on the source format,
platform and system permission; do not assume website sign-ins will carry over.


To repair an existing Volta Space whose colors were flattened by an earlier
import, select **one** source profile, choose the corresponding existing Volta
profile as the destination, and leave **Space colors** as the only selected
data type. This does not re-import tabs, folders, history or bookmarks.
If the destination has a different custom theme already saved for the selected
color, the import leaves it intact and reports the conflict instead of
overwriting it.
