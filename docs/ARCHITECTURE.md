# Architecture

Pointify is a local-first Android application with a Compose design studio and a Samsung-specific native pointer engine.

## Components

- **Studio UI:** adaptive Home, Pointers, Customize and Settings screens; navigation and editing are independent from the native engine.
- **StudioStore:** DataStore-backed drafts, saved designs, active profile identity, favorites, appearance, size preferences and the last pointer request.
- **PointerRenderer:** converts vector geometry or a local imported image into a density-aware ARGB bitmap and hotspot. Android creates the corresponding PointerIcon.
- **SamsungEngine:** detects the observed Samsung OEM interface at runtime and submits native Apply/Restore requests. It reports unavailable APIs or rejected requests instead of pretending to apply a cursor.
- **PointerRequests:** coordinates rendering, engine submission and persisted request state. The optional boot receiver reuses the last request.
- **ProfileFiles:** encodes and validates portable profiles with embedded images; LocalImages owns the private image storage.

## Data flow

Editor → validated PointerDesign → renderer → PointerIcon → Samsung native API → system cursor.

Saving a design changes local state, independently of Apply. Import creates an independent saved profile; Export and Share serialize the selected profile.

The implemented native API sets a global system pointer. Display preferences influence the rendered size at Apply time. Runtime API availability depends on OEM firmware; the app does not intercept input, draw overlays or run a persistent service.

## Distribution

Main and Preview use different application IDs and permanent certificates. Optimized APKs are built with R8 and resource shrinking. Untrusted PR code never runs in the privileged Preview signer.
