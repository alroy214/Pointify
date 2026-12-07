# Architecture

Pointify is a local-first Android application with a Compose design studio and a Samsung-specific native pointer engine.

## Components

- **Studio UI:** adaptive Home, Pointers, Customize and Settings screens; navigation and editing are independent from the native engine.
- **StudioStore:** DataStore-backed Home design, saved designs, active profile identity, favorites, appearance, size preferences and the last pointer request.
- **PointerRenderer:** converts vector geometry or a local imported image into a density-aware ARGB bitmap and hotspot. Android creates the corresponding PointerIcon.
- **SamsungEngine:** detects the observed Samsung OEM interface at runtime and submits native Apply/Restore requests. It reports unavailable APIs or rejected requests instead of pretending to apply a cursor.
- **PointerRequests:** serializes native Apply, Restore, Preview and boot requests. Preview renders the rollback pointer first, submits a temporary candidate, and requests rollback after five seconds or cancellation without persisting the candidate. The optional boot receiver reuses the last persisted request.
- **ProfileFiles:** strict versioned JSON schema and bounded canonical Base64 input; LocalImages validates static images, normalizes them to PNG and owns private image storage.

## Data flow

Editor → validated PointerDesign → renderer → PointerIcon → Samsung native API → system cursor.

The editor selection and unsaved changes are temporary. Saving a design updates the library independently of Apply; successfully applying a design updates the persisted Home selection and last native request. Leaving the editor discards unsaved changes after confirmation. Home quick adjustments remain explicit local changes. Import creates an independent saved profile; Export and Share serialize the selected profile. Preview uses Pointify's own persisted last request (or the system default), not a native readback. Lifecycle cancellation requests rollback, but process death and OEM errors can prevent restoration. No persistent service is introduced.

The implemented native API sets a global system pointer. Display preferences influence the rendered size at Apply time. Runtime API availability depends on OEM firmware; the app does not intercept input, draw overlays or run a persistent service.

## Distribution

Main and Preview use different application IDs and permanent certificates. Optimized APKs are built with R8 and resource shrinking. Untrusted PR code never runs in the privileged Preview signer.
