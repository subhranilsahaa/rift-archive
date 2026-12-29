# Private development key
The included keystore is dedicated to this debug app, created for this project. Password and alias are configured in the build scripts (android / androiddebugkey).
Keep this private if you want later builds to update the original debug APK without uninstalling. It is not a production signing key.
The .gitignore excludes the keystore. Do not publish it to GitHub. Generate a separate secure signing key for any public release.
