# Third-party licenses
AndroidX, Kotlin and Gradle dependencies have their own licenses. Generate and verify the full resolved dependency notice inventory before release. No external raster pointer images are bundled.

## Modern DeX / Android vector cursor

Copyright 2024 The Android Open Source Project. Apache License 2.0. Adapted geometry from [pointer_arrow_vector.xml](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/res/res/drawable/pointer_arrow_vector.xml) and hotspot from pointer_arrow_vector_icon.xml. See `app/src/main/assets/licenses/AOSP-APACHE-2.0.txt` for the bundled license.

## Pointify Preview local free-text cursor encoder

The Preview APK includes a reduced, quantized data pack derived from
[Sentence Transformers static-similarity-mrl-multilingual-v1](https://huggingface.co/sentence-transformers/static-similarity-mrl-multilingual-v1/tree/b68f4122911bcffcd6e1f695f2d99cd6788972d8),
published under [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0).
Pointify prunes the tokenizer to English, Spanish and Hebrew, projects the model onto
20 cursor-description dimensions, quantizes its token vectors and packs the result
for the local JVM reader. The pack does not contain executable code. It is not the
original general-purpose model and is not affiliated with its publisher.
