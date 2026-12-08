# BlueChat dashboard

Run these commands from the repository root in `nix develop`.

- `./gradlew npmBuildFrontend` installs dependencies, generates the TypeScript client, checks types, and builds the site.
- `npm --prefix frontend run dev` starts Vite on port 5174.
- `npm --prefix frontend run typecheck` checks the app and Vite plugins. The `lint` script runs the same check.
- `npm --prefix frontend test` runs the local Node tests.

After changing `src/main/resources/openapi.yaml`, run `./gradlew openApiGenerate copyClientToFrontend`.
Gradle replaces the client under `frontend/src/client`. Make API changes in the spec.
