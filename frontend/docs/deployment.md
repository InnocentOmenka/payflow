# Static frontend deployment

The app is prepared for Cloudflare Pages or another static host; deployment itself is not configured or verified. The API gateway and Keycloak must be reachable over HTTPS from the deployed site and configured for its exact origin.

## Cloudflare Pages settings

- Framework preset: **Vite**
- Root directory: `frontend`
- Build command: `npm ci && npm run build`
- Build output directory: `dist`
- Node.js version: `24`

`public/_redirects` supplies the SPA fallback so routes such as `/transactions` serve `index.html`; it is not an API proxy. If the gateway shares the Pages origin, configure an API proxy before the SPA fallback. Otherwise set `VITE_API_BASE_URL` to the HTTPS gateway origin and allow the Pages origin through gateway CORS. The production build requires all three Keycloak values and rejects non-HTTPS/loopback identity or cross-origin API URLs.

## Environment configuration

Copy `.env.example` to `.env.local` for local work and fill in the Keycloak values for the selected realm/client. In production, set the same values as Pages build-time environment variables:

- `VITE_API_BASE_URL`: optional gateway base URL; blank uses same-origin `/api`.
- `VITE_KEYCLOAK_URL`, `VITE_KEYCLOAK_REALM`, `VITE_KEYCLOAK_CLIENT_ID`: public identity-provider configuration. Set exact HTTPS redirect URIs for `/`, `/transactions`, and `/assistant` on the deployed hostname, and set the matching web origin. Direct deep-link sign-in returns to the route the user requested.
- `VITE_DEV_API_PROXY_TARGET`: development-server proxy target only; defaults to `http://localhost:18080` and is not used by the production build.

Vite embeds `VITE_*` values into browser assets. They must contain only public URLs and identifiers, never client secrets, API keys, credentials, signing keys, or private tokens. Keep secrets in server-side services. Keycloak must use a public client with the existing authorization-code/PKCE flow.

Changing an environment variable requires a new build. Use separate Pages preview/production values and verify the deployed build communicates only with the intended HTTPS gateway and Keycloak realm. The repository workflow uses reserved `.invalid` public values only to validate compilation; it does not deploy Pages or verify live service integration.

## Release and rollback

1. Review the frontend CI checks and deploy a Pages preview using non-production Keycloak/API configuration.
2. Verify the SPA fallback, direct-route refresh, sign-in/sign-out redirects, API HTTPS/CORS, and the disabled assistant/merchant states against test services.
3. Configure the production public URLs and client identifiers as Pages build-time variables; never add secrets to `VITE_*` variables or static files.
4. Promote the reviewed build using the Cloudflare Pages deployment controls. This repository does not provision Pages resources or trigger production deployment.
5. To roll back a frontend release, promote the last known-good Pages deployment and recheck its configured public environment and identity redirects. Do not roll back or replay financial API operations as part of a static-site rollback.
