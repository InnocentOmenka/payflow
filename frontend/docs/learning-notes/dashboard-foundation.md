# Dashboard foundation: React for Java developers

`App` and `Dashboard` are React components: functions that return a description of the UI. Like Java classes, they organize behavior, but React calls them again when their inputs or state change. A render should describe the UI rather than perform an API request.

Props are inputs to a component, much like method parameters. For example, `<Dashboard logout={auth.logout} />` passes a logout function to `Dashboard({ logout })`. The reusable `Panel` receives a title, a state and a rendering function.

TypeScript interfaces describe the shape of data, similarly to Java DTOs or interfaces. `Customer` in `src/api/customer.ts` has `display_name`, `email`, and the other fields selected by the backend. Unlike a Java runtime class, an interface is erased at runtime, so the API functions also check received JSON before displaying it.

React state is retained across renders and updated through its setter. `const [attempt, setAttempt] = useState(0)` differs from an ordinary Java field: `setAttempt` schedules a new render. The dashboard uses a tagged state (`loading`, `error`, or `ready`) for each section.

`useEffect` runs after rendering to synchronize with an external system. The dashboard starts its requests in an effect and aborts them in its cleanup when it unmounts or refreshes. Its dependency array `[attempt]` causes a new request when the refresh counter changes; it is not a direct equivalent of one Java lifecycle callback.

`fetch` is a browser HTTP client, comparable to Spring's `RestClient` or `WebClient`. The small `get` function refreshes the Keycloak token, sends it as a bearer token, checks HTTP status, parses JSON and validates its shape. HTTP errors do not automatically reject `fetch`, so status must be checked explicitly. The development server proxies `/api` to the gateway; production hosting must also route `/api` to it.

Loading, error and empty states make the outcome clear: waiting for data, a failed request, and a successful request returning no records are different situations. In particular, a 404 can mean either an unavailable route or an inaccessible/missing customer, so it must not be shown as a zero balance. Wallet list responses contain no balance; wallet detail responses supply named balance buckets in minor units. NGN amounts are stored in kobo.
