# Screenshots

One folder per version, named after its release tag (`v0.8.0-alpha`). The screenshot gallery on
[noslop.me](https://noslop.me) shows the newest folder in the public repository, within an hour of it
being published, with no change to the website.

## Adding a set

1. Make a folder named after the version, for example `docs/screenshots/v0.9.0-alpha/`.
2. Put the images in it (`.png`, `.jpg`, `.webp` or `.gif`, up to 8 MB each). Any names work;
   numbered ones (`001.jpg`, `002.jpg`, …) are easiest.
3. Add a `captions.csv` next to them, one line per image:

   ```
   # file,title,description
   001,"Welcome","No accounts, no e-mail, no central servers."
   002,"Your feed","Swipe through the open web with no algorithm."
   ```

   * The first field is the image's file name, with or without its extension (`001` or `001.jpg`).
   * The gallery shows the images in the order of these lines. Images not listed come after, by name,
     titled after their file name.
   * Put a title or description in double quotes when it holds a comma, and write a quote inside it
     twice: `"Say ""hi"""`.
   * Blank lines and lines starting with `#` are skipped.
4. Commit and publish to the public repository (`./release.sh noslop publish`, or the next release).

A folder name must look like a version (`v` and numbers, with an optional suffix); anything else is
ignored. The newest version is the one with the highest numbers.
