# GeeAgentMCP

[ProjectGee.com](https://projectgee.com/) · [How Gee works](https://projectgee.com/rights/how-it-works) · [Technical documentation](https://github.com/Project-Gee-MH-Advocacy/GeeTechnicalDocumentation#readme) · [Source lookup](https://github.com/Project-Gee-MH-Advocacy/GeeTechnicalDocumentation/blob/main/documentation/examples/GeeAgentMCP.md)

Look up one approved public source by ID. This Java 21 library returns its title, edition and URL
for the reader to inspect. The local Model Context Protocol (MCP) tool and client require no server.
The caller supplies the reviewed passage separately when checking a claim.

[Run the tests](#1-run-the-tests) · [Inspect the contract](#2-inspect-the-contract) ·
[Connect the client](#3-connect-the-client) · [Troubleshoot](#4-troubleshoot-a-lookup)

> **Local verification** · Run `bash scripts/test.sh` with JDK 21.
>
> GitHub Actions is paused. Record the revision, commands and results in your review.
> Keep Actions disabled until the owner explicitly resumes it.

```mermaid
sequenceDiagram
    accTitle: A single approval covers one local lookup
    accDescr: The client rechecks the selected entry before sending its ID. It displays its own metadata only after a matching reply and one last freshness check.
    actor Reader
    participant Client as Active view
    participant Index as Local catalogue
    participant Tool as Source tool
    Reader->>Client: Choose DEMO-007
    Client->>Index: Resolve current edition
    Index-->>Client: Reviewed entry
    Client-->>Reader: Show ID, tool and purpose
    alt Decline or replace
        Client->>Client: Invalidate review
    else Confirm once
        Client->>Index: Recheck selected entry
        opt Still current
            Client->>Tool: Submit only DEMO-007
            Tool-->>Client: Metadata or unavailable
            alt Active review and all four fields match
                Client->>Index: Check freshness on read
                Index-->>Client: Current entry or expired
                Client-->>Reader: Show local entry only if current
            else Timeout, replacement or mismatch
                Client->>Client: Discard reply
            end
        end
    end
```

Opening the link always requires a separate reader action. The local adapter makes no network calls.
Metadata identifies a source. A factual answer still requires a separately reviewed passage and evidence check.

## 1. Run the tests

Use Bash and JDK 21 in the repository root.

```bash
bash scripts/test.sh
```

Check `javac -version` against [.java-version](.java-version). Both `javac 21` and patch releases such as
`javac 21.0.2` are valid. Select the same JDK for `java` and `javac`.

The [wrapper](scripts/test.sh) compiles with warnings treated as errors, runs assertions and removes its temporary
classes on exit. A passing run prints `GeeAgentMCP checks passed.` No account, server or third-party library is needed.

[LookupTest](src/test/java/com/projectgee/mcp/LookupTest.java) runs the
[synthetic catalogue example](https://github.com/Project-Gee-MH-Advocacy/GeeTechnicalDocumentation/blob/main/documentation/examples/GeeAgentMCP.md).
It counts calls and controls delayed replies using futures. No example uses a protected record.

## 2. Inspect the contract

[PublicSourceTool](src/main/java/com/projectgee/mcp/PublicSourceTool.java) accepts a decoded `tools/call`
**params** object. A future transport must enforce size bounds and reject duplicate JSON keys before decoding.
The library does not implement JSON-RPC framing, transport or server discovery.

```json
{
  "name": "lookup_public_source",
  "arguments": { "sourceId": "DEMO-007" }
}
```

Require the exact tool name and one string identifier matching `^[A-Z]{2,12}-[0-9]{3}$`.
Do not trim, split or infer a match. The following object is the complete successful **structuredContent**.

```json
{
  "sourceId": "DEMO-007",
  "title": "Sample Library room schedule",
  "edition": "2",
  "url": "https://example.org/guides/sample"
}
```

- **Input or event** — Extra field, invalid ID or wrong tool
  - **Observable outcome** — `INVALID_ARGUMENTS` before reading the catalogue
- **Input or event** — Unknown or ineligible ID, missing or expired index
  - **Observable outcome** — `UNAVAILABLE` and an empty object
- **Input or event** — One approved ID
  - **Observable outcome** — `AVAILABLE` and exactly four string fields
- **Input or event** — Different path on the same host, wrong type or extra result field
  - **Observable outcome** — Client withholds metadata
- **Input or event** — Approval after a decline or a second use of the same review
  - **Observable outcome** — Zero additional calls
- **Input or event** — A delayed reply arrives after replacement
  - **Observable outcome** — New selection remains unchanged

[PublicCatalogue](src/main/java/com/projectgee/mcp/PublicCatalogue.java) takes only reviewed public entries and
an exclusive expiry instant. Duplicate IDs fail construction. An HTTPS URL must have a host and no user information.
The catalogue owner verifies the destination, publisher and edition before inclusion. The tool never searches
protected data. Keep private collections outside both catalogue suppliers.

## 3. Connect the client

Create one [SourceLookupClient](src/main/java/com/projectgee/mcp/SourceLookupClient.java) per view.
Given trusted local snapshot suppliers `publicIndex` and `toolIndex` and a shared `Clock clock`, wire the adapter as follows.

```java
PublicSourceTool tool = new PublicSourceTool(toolIndex, clock);
SourceLookupClient client = new SourceLookupClient(publicIndex, clock,
        request -> CompletableFuture.completedFuture(tool.call(request.fields())));
```

1. Call `select("DEMO-007")`. If the review is absent, keep the existing guide available.
   Display the review’s `destination()`, `sourceId()` and `purpose()`. Explain that this lookup stays local.
2. On explicit confirmation call `approve(review)`. Its boolean reports whether the approval was consumed.
   A new selection requires a new review, even if its ID is identical. A decline calls `cancel(review)`.
3. Read `state()` and `result()` on the active view. Only `READY` exposes the approved metadata.
   Render the title as plain text and recheck the result before a separate open action.
4. Cancel on dismissal. A cancellation requests that the future stop and invalidates the review immediately.
   A cancellation cannot retract an already dispatched request. Late replies cannot restore a cancelled view.

Use in-memory, non-blocking suppliers and an adapter that returns a fresh future immediately. The client expires
a pending future after 5,000 ms. It verifies the public selection before dispatch, on completion and again
when the view reads the result. Compare all four fields exactly. Never follow instructions embedded in a label.

### 3.1 When a reply arrives late

A source lookup and an evidence check answer different questions. The local tool can confirm the edition
of a schedule. Only a reviewed passage can establish the opening hour. The Java DEV agent uses
a separate catalogue for that step. Its `GeeRpcFormat` v1 messages and these MCP parameters have
different fields and validators.

Follow the `cancellation()` test in [LookupTest](src/test/java/com/projectgee/mcp/LookupTest.java).

- **Action** — Approve `DEMO-007` and hold its reply
  - **Active view** — `PENDING`
  - **What the reader can open** — Nothing yet
- **Action** — Select and approve `MAP-008`
  - **Active view** — `READY`
  - **What the reader can open** — The library map
- **Action** — Release the delayed schedule reply
  - **Active view** — `READY`
  - **What the reader can open** — Still the map

The fixture deliberately refuses to cancel the first future. Its reply has all four correct fields.
The review identity check prevents the schedule from replacing the map. Keep that check
when changing the asynchronous adapter.

**What if a callback changes the selection?** A catalogue read can cancel or replace a review
before it returns. In `reentrantRevalidation()`, approval of the old review must fail without
dispatching a call. In `nestedApproval()`, a nested approval may already have sent the lookup.
The outer approval must leave the call count at one. Run `bash scripts/test.sh` after changing either path.

## 4. Troubleshoot a lookup

For a failed lookup, check the fixture shape first, then the clock, expiry and approved edition on each side.
A mismatched destination requires catalogue review. A retry starts with a fresh selection and approval.
If a release changes the contract, restore the previous reviewed client, tool and compatible catalogue together
and rerun the tests before reconnecting a consumer.

A public ID can reveal the reader’s interests. Keep reviews and replies in memory for the active interaction.
Do not log IDs, titles, URLs, payloads or exception contents. Report errors with synthetic reproductions only.
Keep external transport, credentials, model calls and passage retrieval outside this package.
