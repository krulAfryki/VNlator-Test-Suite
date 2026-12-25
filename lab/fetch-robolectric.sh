#!/usr/bin/env bash
# Puts the Android classes Robolectric runs the tests with (Android 9, and 15 for its own start) into the local Maven
# repository, so that the tests do not depend on one server. Every file is checked against the SHA-512 below, wherever
# it came from.
set -euo pipefail
repository="${M2_REPOSITORY:-$HOME/.m2/repository}"
while read -r version ext sum; do
  name=android-all-instrumented-$version.$ext
  path=org/robolectric/android-all-instrumented/$version
  file="$repository/$path/$name"
  mkdir -p "$repository/$path"
  if ! echo "$sum  $file" | sha512sum -c --status 2>/dev/null; then
    done=
    for base in https://maven-central.storage-download.googleapis.com/maven2 https://repo.maven.apache.org/maven2; do
      if curl -fsSL --retry 3 --retry-delay 5 -o "$file.part" "$base/$path/$name" &&
          echo "$sum  $file.part" | sha512sum -c --status; then
        mv "$file.part" "$file"
        done=1
        break
      fi
      echo "$name: not from $base" >&2
    done
    [ -n "$done" ] || { echo "cannot fetch $name" >&2; exit 1; }
  fi
  printf %s "$sum" > "$file.sha512"
  echo "$name is ready"
done <<'FILES'
9-robolectric-4913185-2-i7 pom 0c0048dd6cb9dc1fc81038ae9ef77383c842941e17ca5e961d0f9d3f0dda91c2ce31ca8ca11634e613927dbcc75259e39ed5e39ad5406a0ed4316576e0dc7a77
9-robolectric-4913185-2-i7 jar 24687b9ea919eb20f5e27e47274f2aa711e98eb332d4769d34044a3b4952a71393831d0a3f61ba726dc8fe220673a76138c11a0716f304999e5b029146fe88eb
15-robolectric-12650502-i7 pom 2fd37e590a1cc4e661975041a53a307f27e01aa56a4f391325d6644a435d46ce194f1ee9f8acaf8dfd164f8a9fe9b86fe2a0045b515964a3e8d7f02042732c3c
15-robolectric-12650502-i7 jar 87bdd0341838f5f630e1ff412ab29cb2f06e0f8cb7751f14679d11b4ee6084873001f8f6a8581ae6e139fa7c9a654b632412827430f984ebecc3c2588674f7e7
FILES
