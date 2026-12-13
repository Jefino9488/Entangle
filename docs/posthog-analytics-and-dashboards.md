# Entangle PostHog Telemetry, Retrieval Analytics & Dashboards

- **PostHog Cloud Project ID**: `814073`
- **Ingest Host**: `https://us.i.posthog.com`
- **Android SDK**: `com.posthog:posthog-android:4.3.4` (`com.posthog:posthog:7.4.4`)
- **Telemetry Schema Version**: `1`

---

## 1. Metric Definitions & Methodological Caution

Entangle strictly separates observed interaction signals from ground-truth retrieval precision:

| Metric | Definition | What it measures |
| --- | --- | --- |
| **Click-through rate (CTR)** | `connection_result_opened` / `connection_result_impressed` | **User engagement & curiosity** with surfaced cards — high rank-1 click share can reflect position bias rather than correctness. |
| **Feedback coverage** | `count(distinct connection_id with connection_feedback_submitted)` / `count(distinct connection_id with connection_result_impressed)` | **Explicit evaluation participation** — indicates what fraction of impressions received human thumbs ratings. |
| **Positive feedback rate** | `count(vote = 'up')` / `count(vote IN ('up', 'down'))` (using latest vote per `(retrieval_request_id, connection_id)`) | **Perceived quality among explicitly rated results** — conditional on users choosing to vote; do **not** treat CTR or thumbs-up rate as absolute retrieval accuracy. |
| **Ground-truth precision** | Measured offline against independently labelled relevance datasets | **Absolute retrieval accuracy**. Use the safe developer export (`Export Feedback JSON`) to bootstrap labelled evaluation sets without leaking source text by default. |

User thumbs votes are **never** used to automatically adjust hybrid ranking weights (`w1..w4`) inside Entangle.

---

## 2. Multi-APK Tester Configuration (3+ Installations)

Each independent APK install generates and persists its own random UUIDv4 (`install_id`), which is bound as PostHog's anonymous `distinct_id` (`PersonProfiles.IDENTIFIED_ONLY`, zero emails/names/AAID).

Set `tester_alias` per build or interactively at runtime under **Settings → Privacy & Diagnostics → Debug tester alias**:

```bash
# Tester 01 APK
./gradlew assembleDebug -PposthogApiKey=phc_... -PtelemetryTesterAlias=tester_01

# Tester 02 APK
./gradlew assembleDebug -PposthogApiKey=phc_... -PtelemetryTesterAlias=tester_02

# Tester 03 APK
./gradlew assembleDebug -PposthogApiKey=phc_... -PtelemetryTesterAlias=tester_03
```

---

## 3. Event Correlation Schema (`schema_version = 1`)

Common properties attached automatically (after strict redaction):
- `schema_version`, `install_id`, `tester_alias`, `app_version`, `build_type`, `android_version`, `device_model`, `retrieval_mode`, `timestamp`

Connection & retrieval events carry:
- `retrieval_request_id` (`req_<16hex>` per double-tap query)
- `connection_id` (`conn_<16hex>` deterministic per `(sourcePassageId, targetPassageId, channel, relationshipType)`)
- `statement_id` (`stmt_<16hex>` deterministic per assertion/evidence or fallback)
- `source_document_ref` / `target_document_ref` (`doc_<16hex>`)
- `channel`, `rank`, `duration_ms`

---

## 4. Creating the 5 PostHog Dashboards (Project `814073`)

In PostHog Cloud (**Product Analytics → Dashboards → + New dashboard**), create the five dashboards below. Every visualization can be created either via PostHog **Insights / Trends** or **SQL (HogQL)**.

---

### Dashboard A: Usage

1. **Active tester installations (DAU / WAU by alias)**
   - **Chart type**: Bar / Trend
   - **HogQL**:
     ```sql
     SELECT
       toDate(timestamp) AS day,
       properties.tester_alias AS tester_alias,
       uniqExact(distinct_id) AS installations
     FROM events
     WHERE event IN ('installation_active', 'retrieval_started', 'dictionary_lookup_started')
     GROUP BY day, tester_alias
     ORDER BY day DESC
     ```
2. **Double-tap retrieval frequency**
   - **Insights**: Trend on `retrieval_started`, grouped by `tester_alias` & `retrieval_mode`.
3. **Dictionary lookup frequency**
   - **Insights**: Trend on `dictionary_lookup_started`, grouped by `book_subject`.
4. **Connected book openings**
   - **Insights**: Trend on `connected_book_opened`, filtered `properties.success = true`, broken down by `source_type` (`local` vs `google_drive`).
5. **Google Drive usage & metadata fetches**
   - **HogQL**:
     ```sql
     SELECT
       event,
       count() AS total,
       round(avg(toFloat(properties.duration_ms)), 1) AS avg_ms
     FROM events
     WHERE event IN ('drive_auth_completed', 'drive_metadata_fetched', 'drive_range_downloaded', 'drive_revision_detected')
       AND timestamp >= now() - INTERVAL 14 DAY
     GROUP BY event
     ```

---

### Dashboard B: Connection Relevance

> Filter all cards to `properties.retrieval_request_id != ''`. Remember: CTR measures engagement; Positive Feedback Rate measures sentiment only among rated results.

1. **Result impressions (`connection_result_impressed`)**
   - Trend `Total count` of `connection_result_impressed` (rule: `>= 50%` visible for `1,000 ms`, deduplicated per `(retrieval_request_id, connection_id)`).
2. **Result click-through rate (CTR — Engagement)**
   - **HogQL**:
     ```sql
     SELECT
       properties.channel AS channel,
       countIf(event = 'connection_result_impressed') AS impressions,
       countIf(event = 'connection_result_opened') AS opens,
       round(opens * 100.0 / nullIf(impressions, 0), 2) AS ctr_pct
     FROM events
     WHERE event IN ('connection_result_impressed', 'connection_result_opened')
       AND timestamp >= now() - INTERVAL 30 DAY
     GROUP BY channel
     ORDER BY impressions DESC
     ```
3. **Feedback coverage (Participation)**
   - **HogQL**:
     ```sql
     WITH
       imp AS (SELECT DISTINCT properties.connection_id AS cid FROM events WHERE event = 'connection_result_impressed'),
       fb AS (SELECT DISTINCT properties.connection_id AS cid FROM events WHERE event IN ('connection_feedback_submitted', 'connection_feedback_changed'))
     SELECT
       count() AS impressed_connections,
       countIf(fb.cid != '') AS rated_connections,
       round(rated_connections * 100.0 / nullIf(impressed_connections, 0), 2) AS feedback_coverage_pct
     FROM imp
     LEFT JOIN fb USING (cid)
     ```
4. **Latest vote resolution helper & Positive / Negative feedback rate**
   - Because testers can change votes (`connection_feedback_changed`) or clear them (`connection_feedback_cleared`), compute net ratings using the latest feedback event per `connection_id`:
   - **HogQL (By Retrieval Channel, Rank, Retrieval Mode, Book Subject)**:
     ```sql
     WITH latest_votes AS (
       SELECT
         properties.connection_id AS cid,
         argMax(
           multiIf(
             event = 'connection_feedback_changed', properties.new_vote,
             event = 'connection_feedback_cleared', 'cleared',
             properties.vote
           ),
           timestamp
         ) AS final_vote,
         argMax(properties.feedback_reason, timestamp) AS reason,
         any(properties.channel) AS channel,
         any(toInt(properties.rank)) AS rank_pos,
         any(properties.retrieval_mode) AS retrieval_mode,
         any(properties.source_category) AS book_subject
       FROM events
       WHERE event IN ('connection_feedback_submitted', 'connection_feedback_changed', 'connection_feedback_cleared')
         AND timestamp >= now() - INTERVAL 30 DAY
       GROUP BY cid
       HAVING final_vote IN ('up', 'down')
     )
     SELECT
       channel,
       countIf(final_vote = 'up') AS thumbs_up,
       countIf(final_vote = 'down') AS thumbs_down,
       round(thumbs_up * 100.0 / count(), 2) AS positive_rate_pct,
       round(thumbs_down * 100.0 / count(), 2) AS negative_rate_pct
     FROM latest_votes
     GROUP BY channel
     ORDER BY (thumbs_up + thumbs_down) DESC
     ```
   - Duplicate this query changing `GROUP BY` to:
     - `rank_pos` (**Feedback by connection rank**, checking whether ranks 1–3 outperform 4+)
     - `retrieval_mode` (**Feedback by retrieval mode**: `FP32_EXACT` vs `HYBRID_BINARY_INT8`)
     - `book_subject` (**Feedback by book subject/category**)
     - `reason` (**Negative reason breakdown**: `unrelated`, `wrong_context`, `wrong_concept`, `duplicate`, `incorrect_reference`, `poor_extraction`, `other`)

---

### Dashboard C: Retrieval Performance

1. **Retrieval p50 & p95 latency (`retrieval_completed`) by mode & device**
   - **HogQL**:
     ```sql
     SELECT
       properties.retrieval_mode AS mode,
       properties.device_model AS device,
       count() AS queries,
       round(quantileExact(0.50)(toFloat(properties.duration_ms)), 1) AS total_p50_ms,
       round(quantileExact(0.95)(toFloat(properties.duration_ms)), 1) AS total_p95_ms,
       round(quantileExact(0.95)(toFloat(properties.binary_scan_ms)), 1) AS binary_p95_ms,
       round(quantileExact(0.95)(toFloat(properties.int8_rerank_ms)), 1) AS int8_rerank_p95_ms,
       round(quantileExact(0.95)(toFloat(properties.grouped_retrieval_duration_ms)), 1) AS grouped_p95_ms
     FROM events
     WHERE event = 'retrieval_completed'
       AND coalesce(toBool(properties.cache_hit), false) = false
     GROUP BY mode, device
     ORDER BY queries DESC
     ```
2. **Embedding index generation & hybrid validation latency (`semantic_index_generated`)**
   - **HogQL**:
     ```sql
     SELECT
       properties.retrieval_mode AS mode,
       count() AS runs,
       round(avg(toFloat(properties.duration_ms)), 1) AS avg_embed_ms,
       sum(toInt(properties.embedded_passages)) AS passages_embedded,
       countIf(toBool(properties.success) = false) AS failures
     FROM events
     WHERE event = 'semantic_index_generated'
     GROUP BY mode
     ```
3. **Retrieval failure rate (`retrieval_failed` vs `retrieval_started`)**
   - **HogQL**:
     ```sql
     SELECT
       toDate(timestamp) AS day,
       countIf(event = 'retrieval_started') AS started,
       countIf(event = 'retrieval_failed') AS failed,
       round(failed * 100.0 / nullIf(started, 0), 2) AS failure_rate_pct
     FROM events
     WHERE event IN ('retrieval_started', 'retrieval_failed')
     GROUP BY day
     ORDER BY day DESC
     ```

---

### Dashboard D: Dictionary Quality

1. **Rank-1 vs alternative meaning selection rate**
   - **HogQL**:
     ```sql
     SELECT
       properties.dictionary_provider AS provider,
       properties.detected_domain AS domain,
       count() AS selections,
       countIf(toInt(properties.rank) = 1) AS rank1_selected,
       countIf(toInt(properties.rank) > 1) AS alt_selected,
       round(rank1_selected * 100.0 / count(), 1) AS rank1_pct,
       round(alt_selected * 100.0 / count(), 1) AS alt_pct
     FROM events
     WHERE event = 'dictionary_sense_selected'
     GROUP BY provider, domain
     ```
2. **Negative dictionary meaning feedback (`dictionary_meaning_feedback`)**
   - **HogQL**:
     ```sql
     SELECT
       properties.detected_domain AS domain,
       properties.dictionary_provider AS provider,
       countIf(properties.vote = 'up') AS positive,
       countIf(properties.vote = 'down') AS negative
     FROM events
     WHERE event = 'dictionary_meaning_feedback'
     GROUP BY domain, provider
     ```

---

### Dashboard E: Debug Diagnostics

1. **PDF Extraction Failures (`pdf_import_failed`) & Spaced-Letter Artifacts (`pdf_spaced_letters_detected`)**
   - Group `pdf_import_failed` by `failure_category` & `app_version`; track `spaced_char_ratio` on `pdf_spaced_letters_detected`.
2. **Google Drive Failures (`drive_request_failed`)**
   - Group by `operation`, `http_status_category`, `failure_category`, `network_status`.
3. **Reader Page-Loading Failures (`reader_page_failed`)**
   - Group by `reader_role`, `source_type`, `failure_category`, `device_model`.
4. **Semantic Index Sidecar Errors (`semantic_sidecar_validated`)**
   - Filter `properties.valid = false` grouped by `failure_category`.
5. **Rust Native / ViewModel Exceptions (`$exception` + Logs)**
   - Inspect PostHog **Error Tracking** & **Logs** filtered by `error_category` / `service.name = 'entangle-android'`.

---

## 5. Additional Example Relevance Evaluation Queries

### Rank-by-Rank Agreement Between Opens and Explicit Feedback
```sql
SELECT
  toInt(properties.rank) AS rank_pos,
  countIf(event = 'connection_result_impressed') AS impressions,
  countIf(event = 'connection_result_opened') AS opens,
  countIf(event = 'connection_feedback_submitted' AND properties.vote = 'up') AS thumbs_up,
  countIf(event = 'connection_feedback_submitted' AND properties.vote = 'down') AS thumbs_down
FROM events
WHERE event IN ('connection_result_impressed', 'connection_result_opened', 'connection_feedback_submitted')
GROUP BY rank_pos
ORDER BY rank_pos ASC
```

### Channel Precision Proxy Comparison Between FP32 Exact and Hybrid Binary+INT8
```sql
SELECT
  properties.retrieval_mode AS mode,
  properties.channel AS channel,
  count() AS total_votes,
  round(countIf(properties.vote = 'up') * 100.0 / count(), 2) AS positive_vote_pct
FROM events
WHERE event = 'connection_feedback_submitted'
GROUP BY mode, channel
ORDER BY mode, total_votes DESC
```

---

## 6. Safe Developer Feedback Export & Consent-Gated Single-Connection Export

- **Safe Feedback Evaluation Export**: **Settings → Privacy & Diagnostics → Export Feedback JSON** (or **Debug Diagnostics → Export Feedback**) produces a `FeedbackEvaluationExport` JSON containing `retrieval_request_id`, `connection_id`, `statement_id`, `vote`, `feedback_reason`, `channel`, `rank`, `retrieval_mode`, `app_version`, `tester_alias`, `install_id`, `source_document_ref`, `target_document_ref`, `source_category`, and `target_category` with `containsSourceText = false`.
- **Single-Connection Local Diagnostic Export**: gated behind an explicit local consent checkbox (`userConsentedLocalOnly`) in the Debug sheet; excerpts are excluded unless explicitly consented and are never sent to PostHog.

---

## 7. Known Limitations

1. **Unrated items**: Non-opened results are never inferred to be irrelevant (`connection_result_dismissed` is recorded only on explicit dismiss).
2. **Release opt-in**: Release builds disable telemetry collection (`TELEMETRY_DEFAULT_ENABLED = false`) unless the user explicitly enables it under Settings → Privacy & Diagnostics.
3. **Offline cache boundary**: The local bounded event queue retains up to `500` events for up to `14` days before oldest-first eviction occurs if a device stays offline continuously.
4. **Offline dictionary**: Currently uses the bundled offline Princeton WordNet 3.1 asset (`wordnet31_offline`); online dictionary providers are not yet integrated, though the telemetry schema includes `dictionary_provider` and `is_online` for future providers.
