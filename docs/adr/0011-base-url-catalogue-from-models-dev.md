# Base URL catalogue comes from models.dev, mapped by protocol

The **AI authoring page** lets users fetch model lists from their configured provider, and now additionally fetches base URLs so they do not have to know provider endpoints by heart. The app reads the public provider catalogue at `https://models.dev/api.json` on demand, hides entries with no `api` URL, and maps each entry's `npm` protocol marker to the matching **authoring provider**: `@ai-sdk/anthropic` entries select the Anthropic provider (stripping the catalogue's trailing `/v1`, because Gyatt's Anthropic adapter appends `/v1/messages` and `/v1/models` itself), while OpenAI-compatible, OpenAI-SDK, OpenRouter and merge-gateway entries select the OpenAI-compatible provider with their URL as listed. Picking an entry sets provider and base URL together; the catalogue is convenience input, not stored configuration, and no list is bundled or hosted by this project.

## Considered Options

- **Bundle a curated base-URL preset list** — offline and tiny, but goes stale as providers appear and would still need app releases to add endpoints; rejected because the user asked to *fetch* base URLs like model lists.
- **Host a curated JSON list from this repo** — keeps control over entries and payload size, but adds a file to maintain and still duplicates a public directory; models.dev already carries the protocol metadata needed to map entries.
- **List every catalogue entry without protocol mapping** — simpler code, but Anthropic-protocol endpoints would be filled into the OpenAI-compatible provider and fail at call time; rejected in favour of mapping and normalising the provider and base URL.

## Consequences

- **Base URL** becomes visible and editable for all four providers (empty means the provider default; OpenAI-compatible still requires one). A manual provider-chip switch clears Base URL so a stale endpoint cannot redirect the new provider; picking a catalogue entry sets both atomically.
- Fetching the ~7 MB catalogue is a network action with a status/error card mirroring **Fetch models**; entries are parsed defensively, malformed entries are skipped, and errors are scrubbed of URLs and keys. The response is not cached across process lifetime.
- Adding a new provider protocol to models.dev requires updating the mapping table; unknown protocol markers fall back to the OpenAI-compatible provider.
- Picker rows show the provider name, base URL and a protocol tag so the mapping is visible before selection; picking clears any fetched model suggestions for the previous endpoint.
