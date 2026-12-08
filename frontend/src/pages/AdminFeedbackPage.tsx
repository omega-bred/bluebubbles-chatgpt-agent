import React from "react";

import type { AuthState } from "../auth/useKeycloak";
import type { AdminFeedbackItem, AdminFeedbackListResponse } from "../client";
import { AdminLayout, MetricTile, RefreshButton } from "../components/AdminLayout";
import { adminApi, type AdminFeedbackFilter } from "../services/api-client";
import { trackEvent } from "../services/analytics";
import { adminError } from "../utils/admin-error";
import { formatCount, formatDateTime, formatLabel } from "../utils/format";

const filters: AdminFeedbackFilter[] = ["unread", "read", "all"];

export function AdminFeedbackPage({ auth }: { auth: AuthState }) {
  const [status, setStatus] = React.useState<AdminFeedbackFilter>("unread");
  const [data, setData] = React.useState<AdminFeedbackListResponse | null>(null);
  const [error, setError] = React.useState<string | null>(null);
  const [loading, setLoading] = React.useState(false);
  const [updatingId, setUpdatingId] = React.useState<string | null>(null);

  const load = React.useCallback(async () => {
    if (!auth.ready || !auth.authenticated || !auth.admin) {
      return;
    }
    setLoading(true);
    try {
      const feedback = await adminApi.listFeedback(status);
      setData(feedback);
      trackEvent("web_admin_feedback_loaded", {
        filter: status,
        total_count: feedback.total_count || 0,
        unread_count: feedback.unread_count || 0,
      });
      setError(null);
    } catch (err) {
      const error = adminError(err, "Unable to load feedback.");
      trackEvent("web_admin_feedback_failed", { filter: status, status_code: error.status });
      setError(error.message);
    } finally {
      setLoading(false);
    }
  }, [auth.ready, auth.admin, auth.authenticated, status]);

  React.useEffect(() => {
    void load();
  }, [load]);

  const items = data?.items || [];

  async function toggleRead(item: AdminFeedbackItem) {
    if (!item.feedback_id) {
      return;
    }
    setUpdatingId(item.feedback_id);
    try {
      const markRead = item.read_status === "unread";
      if (markRead) {
        await adminApi.markFeedbackRead(item.feedback_id);
      } else {
        await adminApi.markFeedbackUnread(item.feedback_id);
      }
      trackEvent("web_admin_feedback_action", { action: markRead ? "mark_read" : "mark_unread" });
      await load();
    } catch (err) {
      setError(adminError(err, "Unable to update feedback.").message);
    } finally {
      setUpdatingId(null);
    }
  }

  return (
    <AdminLayout
      auth={auth}
      page="feedback"
      summary={`${formatCount(data?.unread_count)} unread / ${formatCount(data?.total_count)} total`}
    >
      <section className="admin-toolbar feedback-toolbar">
        <div className="segmented-control" aria-label="Feedback status">
          {filters.map((filter) => (
            <button
              className={status === filter ? "active" : ""}
              key={filter}
              onClick={() => {
                trackEvent("web_admin_feedback_filter", { filter });
                setStatus(filter);
              }}
            >
              {formatLabel(filter)}
            </button>
          ))}
        </div>
        <RefreshButton loading={loading} onRefresh={load} />
      </section>

      {error ? <p className="error-banner">{error}</p> : null}

      <section className="admin-stat-grid feedback-stat-grid">
        <MetricTile label="Unread" value={formatCount(data?.unread_count)} />
        <MetricTile label="Read" value={formatCount(data?.read_count)} />
        <MetricTile label="Total" value={formatCount(data?.total_count)} />
      </section>

      <section className="feedback-inbox" aria-label="Feedback inbox">
        {items.length === 0 ? (
          <article className="empty-state">
            <h2>No feedback here.</h2>
            <p>The selected inbox is clear.</p>
          </article>
        ) : (
          items.map((item) => (
            <article
              className={`feedback-item ${item.read_status === "unread" ? "unread" : ""}`}
              key={item.feedback_id}
            >
              <header>
                <div>
                  <p className="eyebrow">{formatLabel(item.category, "General")}</p>
                  <h2>Account #{item.account_bucket || "unknown"}</h2>
                </div>
                <span className="feedback-status">{statusLabel(item.read_status)}</span>
              </header>
              <p className="feedback-text">{item.feedback_text}</p>
              <div className="feedback-meta">
                <span>{formatDateTime(item.submitted_at)}</span>
                <span>{item.transport || "unknown transport"}</span>
                {item.sender ? <span title={item.sender}>Sender {item.sender}</span> : null}
                {item.chat_guid ? <span title={item.chat_guid}>Chat {item.chat_guid}</span> : null}
                {item.message_guid ? (
                  <span title={item.message_guid}>Message {item.message_guid}</span>
                ) : null}
              </div>
              <footer>
                <span title={item.account_id}>Canonical account {item.account_id}</span>
                <button
                  className="button button-secondary compact"
                  disabled={updatingId === item.feedback_id}
                  onClick={() => void toggleRead(item)}
                >
                  {item.read_status === "unread" ? "Mark read" : "Mark unread"}
                </button>
              </footer>
            </article>
          ))
        )}
      </section>
    </AdminLayout>
  );
}

function statusLabel(value: string | undefined): string {
  return value === "read" ? "Read" : "Unread";
}
