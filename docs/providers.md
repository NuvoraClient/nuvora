# Sources and Nuvora Addons

## Direct media

The M3U adapter reads a UTF-8 byte stream and yields individual source records. Preserve the provider identifier and group. Map radio flags, series paths, live paths, positive durations and common movie extensions in that order. Treat unclassified streams as live. Use `packages/providers/direct.ts` to validate browser playback addresses. A valid client URL does not authorize an outbound server request.

Only import authorized lists. Direct playback may expose tokens to the device and local process list. Do not include real addresses in diagnostics. Provider URL changes currently create a new library entry.

## Offline addon inspection

Run the following command at the repository root.

```sh
npm run addon -- tests/fixtures/manifest.json tests/fixtures/catalog.json
```

The example reports one accepted item, one duplicate and one rejected item. Each input must be local JSON up to 1 MiB. The optional catalog accepts at most 10,000 rows. Nuvora reads data only and runs no plugin code.

This subset follows the Stremio SDK [manifest](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/manifest.md) and [metadata](https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/api/responses/meta.md) formats. Resource checks consider type and identifier prefixes. Keep provider IDs scoped to the source. Never combine unrelated titles solely by name.

Remote installation, provider authentication, live resource requests, access policies and compatibility with specific third-party addons still need implementation and testing. Before enabling network access, validate destinations and redirects, isolate responses, cap request time and response size, and test provider failure independently.
