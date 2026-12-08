import React from "react";

import type { AuthState } from "../auth/useKeycloak";
import type {
  AdminAccountBlockListResponse,
  AdminAccountBlockTargetType,
  AdminBlockedAccountItem,
  AdminBucketModelStats,
  AdminPremiumGrantTargetType,
  AdminRateLimitUsage,
  AdminRateLimitUsageResponse,
  AdminSenderStats,
  AdminStatsBucket,
  AdminSubscriptionItem,
  AdminSubscriptionListResponse,
  AdminStatsResponse,
  AdminToolAccountTypeStats,
  AdminToolStats,
} from "../client";
import { AdminLayout, MetricTile, RefreshButton } from "../components/AdminLayout";
import { adminApi } from "../services/api-client";
import { trackEvent } from "../services/analytics";
import { adminError } from "../utils/admin-error";
import { formatCount, formatDateTime, formatLabel, formatSubscriptionStatus } from "../utils/format";

const bucketDateFormat = new Intl.DateTimeFormat(undefined, {
  month: "short",
  day: "numeric",
  hour: "numeric",
  minute: "2-digit",
});

const minimumVisibleFraction = 0.02;
const accountIdPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function inferPremiumGrantTargetType(target: string): AdminPremiumGrantTargetType | undefined {
  if (accountIdPattern.test(target)) {
    return "account_id";
  }
  if (target.includes("@")) {
    return "email";
  }
  const digitCount = target.replace(/\D/g, "").length;
  if (digitCount >= 7) {
    return "phone";
  }
  return undefined;
}

type BlockAction = "block" | "unblock";

const accountBlockTargetTypes: Array<{ value: AdminAccountBlockTargetType; label: string }> = [
  { value: "account_id", label: "Account ID" },
  { value: "imessage_email", label: "BlueChat email" },
  { value: "imessage_phone", label: "BlueChat phone" },
  { value: "lxmf_address", label: "LXMF address" },
  { value: "website_subject", label: "Website subject" },
  { value: "website_email", label: "Website email" },
];

export function AdminPage({ auth }: { auth: AuthState }) {
  const [fromInput, setFromInput] = React.useState(() =>
    toLocalInputValue(new Date(Date.now() - 24 * 60 * 60 * 1000)),
  );
  const [toInput, setToInput] = React.useState(() => toLocalInputValue(new Date()));
  const [data, setData] = React.useState<AdminStatsResponse | null>(null);
  const [limitData, setLimitData] = React.useState<AdminRateLimitUsageResponse | null>(null);
  const [subscriptionData, setSubscriptionData] = React.useState<AdminSubscriptionListResponse | null>(null);
  const [accountBlockData, setAccountBlockData] =
    React.useState<AdminAccountBlockListResponse | null>(null);
  const [error, setError] = React.useState<string | null>(null);
  const [loading, setLoading] = React.useState(false);
  const [subscriptionAction, setSubscriptionAction] = React.useState<string | null>(null);
  const [manualPremiumAction, setManualPremiumAction] = React.useState<"grant" | "revoke" | null>(null);
  const [manualPremiumTarget, setManualPremiumTarget] = React.useState("");
  const [blockTargetType, setBlockTargetType] =
    React.useState<AdminAccountBlockTargetType>("account_id");
  const [blockTarget, setBlockTarget] = React.useState("");
  const [blockReason, setBlockReason] = React.useState("");
  const [blockAction, setBlockAction] = React.useState<string | null>(null);

  const load = React.useCallback(async () => {
    if (!auth.ready || !auth.authenticated || !auth.admin || !fromInput || !toInput) {
      return;
    }
    setLoading(true);
    try {
      const [stats, limits, subscriptions, accountBlocks] = await Promise.all([
        adminApi.getStatistics(toIso(fromInput), toIso(toInput)),
        adminApi.getRateLimitUsage(),
        adminApi.listSubscriptions(),
        adminApi.listAccountBlocks(),
      ]);
      setData(stats);
      setLimitData(limits);
      setSubscriptionData(subscriptions);
      setAccountBlockData(accountBlocks);
      trackEvent("web_admin_stats_loaded", {
        message_count: stats.total_messages || 0,
        tool_call_count: stats.total_tool_calls || 0,
        subscription_count: subscriptions.subscriptions?.length || 0,
        blocked_account_count: accountBlocks.accounts?.length || 0,
      });
      setError(null);
    } catch (err) {
      const { status, message } = adminError(err, "Unable to load admin statistics.");
      trackEvent("web_admin_stats_failed", { status_code: status });
      setError(message);
    } finally {
      setLoading(false);
    }
  }, [auth.ready, auth.admin, auth.authenticated, fromInput, toInput]);

  React.useEffect(() => {
    void load();
  }, [load]);

  const runSubscriptionAction = React.useCallback(
    async (action: "sync" | "suspend" | "unsuspend", subscriptionId: string) => {
      setSubscriptionAction(`${action}:${subscriptionId}`);
      try {
        if (action === "sync") {
          await adminApi.syncSubscription(subscriptionId);
        } else if (action === "suspend") {
          await adminApi.suspendSubscription(subscriptionId, "Suspended from admin UI");
        } else {
          await adminApi.unsuspendSubscription(subscriptionId);
        }
        trackEvent("web_admin_subscription_action", { action, status: "success" });
        setSubscriptionData(await adminApi.listSubscriptions());
        setError(null);
      } catch (err) {
        trackEvent("web_admin_subscription_action", { action, status: "failed" });
        setError(err instanceof Error ? err.message : "Unable to update subscription.");
      } finally {
        setSubscriptionAction(null);
      }
    },
    [],
  );

  const runManualPremiumAction = React.useCallback(
    async (action: "grant" | "revoke") => {
      const target = manualPremiumTarget.trim();
      if (!target) {
        setError("Enter an email, phone, or account id before changing premium access.");
        return;
      }
      setManualPremiumAction(action);
      try {
        const targetType = inferPremiumGrantTargetType(target);
        if (action === "grant") {
          await adminApi.grantPremium(target, targetType);
        } else {
          await adminApi.revokePremium(target, targetType);
        }
        trackEvent("web_admin_premium_action", { action, status: "success" });
        setSubscriptionData(await adminApi.listSubscriptions());
        setManualPremiumTarget("");
        setError(null);
      } catch (err) {
        trackEvent("web_admin_premium_action", { action, status: "failed" });
        setError(err instanceof Error ? err.message : "Unable to update premium access.");
      } finally {
        setManualPremiumAction(null);
      }
    },
    [manualPremiumTarget],
  );

  const runAccountBlockAction = React.useCallback(
    async (action: BlockAction, target = blockTarget, targetType = blockTargetType) => {
      const trimmedTarget = target.trim();
      if (!trimmedTarget) {
        setError("Enter an account or identity before changing processing access.");
        return;
      }
      setBlockAction(`${action}:${trimmedTarget}`);
      try {
        if (action === "block") {
          await adminApi.blockAccount(trimmedTarget, targetType, blockReason.trim() || undefined);
        } else {
          await adminApi.unblockAccount(trimmedTarget, targetType);
        }
        trackEvent("web_admin_account_block_action", { action, target_type: targetType, status: "success" });
        setAccountBlockData(await adminApi.listAccountBlocks());
        if (target === blockTarget) {
          setBlockTarget("");
          setBlockReason("");
        }
        setError(null);
      } catch (err) {
        trackEvent("web_admin_account_block_action", { action, target_type: targetType, status: "failed" });
        setError(err instanceof Error ? err.message : "Unable to update account block.");
      } finally {
        setBlockAction(null);
      }
    },
    [blockReason, blockTarget, blockTargetType],
  );

  const topModel = data?.models?.[0];
  const topTool = data?.tools?.[0];
  const topLimitUsage = limitData?.usages?.[0];
  const subscriptionStats = subscriptionData?.stats;

  return (
    <AdminLayout
      auth={auth}
      page="statistics"
      summary={
        data?.period
          ? `${formatDateTime(data.period.from)} to ${formatDateTime(data.period.to)}`
          : "Recent message activity"
      }
    >
      <section className="admin-toolbar">
        <div className="segmented-control" aria-label="Statistics period">
          <button onClick={() => applyPreset(24, setFromInput, setToInput)}>24h</button>
          <button onClick={() => applyPreset(24 * 7, setFromInput, setToInput)}>7d</button>
          <button onClick={() => applyPreset(24 * 30, setFromInput, setToInput)}>30d</button>
        </div>
        <label>
          <span>From</span>
          <input
            type="datetime-local"
            value={fromInput}
            onChange={(event) => setFromInput(event.target.value)}
          />
        </label>
        <label>
          <span>To</span>
          <input
            type="datetime-local"
            value={toInput}
            onChange={(event) => setToInput(event.target.value)}
          />
        </label>
        <RefreshButton loading={loading} onRefresh={load} />
      </section>

      {error ? <p className="error-banner">{error}</p> : null}

      <section className="admin-stat-grid">
        <MetricTile label="Messages" value={formatCount(data?.total_messages)} />
        <MetricTile label="Active users" value={formatCount(data?.active_users)} />
        <MetricTile
          label="Messages per user"
          value={(data?.average_messages_per_user || 0).toFixed(1)}
        />
        <MetricTile label="Tool calls" value={formatCount(data?.total_tool_calls)} />
        <MetricTile label="Tool success" value={formatPercent(data?.tool_success_rate)} />
        <MetricTile
          label="Subscriptions"
          value={formatCount(subscriptionStats?.active_subscriptions)}
        />
        <MetricTile
          label="Monthly recurring"
          value={formatMoney(subscriptionStats?.monthly_recurring_amount, subscriptionStats?.currency)}
        />
        <MetricTile label="Top model" value={topModel?.model_label || "None"} />
        <MetricTile label="Top tool" value={formatLabel(topTool?.tool_name)} />
        <MetricTile
          label="Highest quota use"
          value={formatPercent(topLimitUsage?.percentage)}
        />
        <MetricTile label="Blocked accounts" value={formatCount(accountBlockData?.accounts?.length)} />
      </section>

      <section className="admin-content-grid">
        <AdminPanel category="Abuse controls" title="Account processing blocks" wide>
          <AccountBlockAdmin
            action={blockAction}
            blockedAccounts={accountBlockData?.accounts || []}
            reason={blockReason}
            target={blockTarget}
            targetType={blockTargetType}
            onAction={runAccountBlockAction}
            onReasonChange={setBlockReason}
            onTargetChange={setBlockTarget}
            onTargetTypeChange={setBlockTargetType}
          />
        </AdminPanel>

        <AdminPanel category="Models" title="Served by model">
          <div className="model-usage-list">
            {(data?.models || []).length === 0 ? (
              <p className="muted">No messages in this period.</p>
            ) : (
              data?.models?.map((model) => (
                <div className="model-usage-row" key={`${model.model_key}-${String(model.is_premium)}`}>
                  <div>
                    <strong>{model.model_label}</strong>
                    <span>
                      {model.responses_model} / {model.is_premium ? "Paid" : "Free"}
                    </span>
                  </div>
                  <UsageMeter
                    className="model-usage-meter"
                    fraction={Math.max(model.percentage || 0, minimumVisibleFraction)}
                  />
                  <p>
                    {formatCount(model.message_count)} messages /{" "}
                    {formatCount(model.active_users)} users / {formatPercent(model.percentage)}
                  </p>
                </div>
              ))
            )}
          </div>
        </AdminPanel>

        <AdminPanel category="Senders" title="Top accounts">
          <SenderUsage senders={data?.senders || []} />
        </AdminPanel>

        <AdminPanel category="Rate limits" title="Monthly response usage">
          <RateLimitUsage usages={limitData?.usages || []} />
        </AdminPanel>

        <AdminPanel category="Payments" title="Subscriptions" wide>
          <SubscriptionAdmin
            subscriptions={subscriptionData?.subscriptions || []}
            action={subscriptionAction}
            manualPremiumTarget={manualPremiumTarget}
            manualAction={manualPremiumAction}
            onAction={runSubscriptionAction}
            onManualPremiumTargetChange={setManualPremiumTarget}
            onManualAction={runManualPremiumAction}
          />
        </AdminPanel>

        <AdminPanel category="Tools" title="Usage by tool">
          <ToolUsage tools={data?.tools || []} />
        </AdminPanel>

        <AdminPanel category="Account types" title="Tool success mix">
          <ToolAccountTypes accountTypes={data?.tool_account_types || []} />
        </AdminPanel>

        <AdminPanel category="Timeline" title="Message volume">
          <Timeline buckets={data?.timeline || []} />
        </AdminPanel>
      </section>
    </AdminLayout>
  );
}

function AdminPanel({
  category,
  title,
  wide,
  children,
}: {
  category: string;
  title: string;
  wide?: boolean;
  children: React.ReactNode;
}) {
  return (
    <article className={wide ? "admin-panel wide-panel" : "admin-panel"}>
      <header>
        <p className="eyebrow">{category}</p>
        <h2>{title}</h2>
      </header>
      {children}
    </article>
  );
}

function AccountBlockAdmin({
  action,
  blockedAccounts,
  reason,
  target,
  targetType,
  onAction,
  onReasonChange,
  onTargetChange,
  onTargetTypeChange,
}: {
  action: string | null;
  blockedAccounts: AdminBlockedAccountItem[];
  reason: string;
  target: string;
  targetType: AdminAccountBlockTargetType;
  onAction: (action: BlockAction, target?: string, targetType?: AdminAccountBlockTargetType) => Promise<void>;
  onReasonChange: (value: string) => void;
  onTargetChange: (value: string) => void;
  onTargetTypeChange: (value: AdminAccountBlockTargetType) => void;
}) {
  return (
    <div className="account-block-stack">
      <div className="account-block-controls">
        <label>
          <span>Identity type</span>
          <select
            value={targetType}
            onChange={(event) => onTargetTypeChange(event.target.value as AdminAccountBlockTargetType)}
          >
            {accountBlockTargetTypes.map((option) => (
              <option key={option.value} value={option.value}>
                {option.label}
              </option>
            ))}
          </select>
        </label>
        <label>
          <span>Account or identity</span>
          <input
            value={target}
            onChange={(event) => onTargetChange(event.target.value)}
            placeholder="account id, email, phone, or LXMF address"
          />
        </label>
        <label>
          <span>Reason</span>
          <input
            value={reason}
            onChange={(event) => onReasonChange(event.target.value)}
            placeholder="abuse, spam, chargeback, etc."
          />
        </label>
        <button
          className="button compact button-primary"
          disabled={action !== null}
          onClick={() => void onAction("block")}
        >
          {action?.startsWith("block:") ? "Blocking" : "Block"}
        </button>
        <button
          className="button compact button-secondary"
          disabled={action !== null}
          onClick={() => void onAction("unblock")}
        >
          {action?.startsWith("unblock:") ? "Unblocking" : "Unblock"}
        </button>
      </div>

      {blockedAccounts.length === 0 ? (
        <p className="muted">No accounts are currently blocked from processing.</p>
      ) : (
        <div className="account-block-list">
          {blockedAccounts.map((account) => {
            const busy = action?.endsWith(account.account_id || "") || false;
            return (
              <div className="account-block-row" key={account.account_id}>
                <div>
                  <strong>#{account.account_bucket || "unknown"}</strong>
                  <span>
                    {account.reason || "No reason"} / {formatDateTime(account.blocked_at)}
                  </span>
                  <p>{identitySummary(account)}</p>
                </div>
                <button
                  className="button compact button-secondary"
                  disabled={busy}
                  onClick={() => void onAction("unblock", account.account_id, "account_id")}
                >
                  Unblock
                </button>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

function SubscriptionAdmin({
  subscriptions,
  action,
  manualPremiumTarget,
  manualAction,
  onAction,
  onManualPremiumTargetChange,
  onManualAction,
}: {
  subscriptions: AdminSubscriptionItem[];
  action: string | null;
  manualPremiumTarget: string;
  manualAction: "grant" | "revoke" | null;
  onAction: (action: "sync" | "suspend" | "unsuspend", subscriptionId: string) => Promise<void>;
  onManualPremiumTargetChange: (value: string) => void;
  onManualAction: (action: "grant" | "revoke") => Promise<void>;
}) {
  return (
    <div className="subscription-admin-stack">
      <div className="subscription-manual-controls">
        <label>
          <span>Email or phone</span>
          <input
            value={manualPremiumTarget}
            onChange={(event) => onManualPremiumTargetChange(event.target.value)}
            placeholder="name@example.com or +1 555 123 4567"
          />
        </label>
        <button
          className="button compact button-primary"
          disabled={manualAction !== null}
          onClick={() => void onManualAction("grant")}
        >
          {manualAction === "grant" ? "Granting" : "Grant premium"}
        </button>
        <button
          className="button compact button-secondary"
          disabled={manualAction !== null}
          onClick={() => void onManualAction("revoke")}
        >
          {manualAction === "revoke" ? "Revoking" : "Revoke manual"}
        </button>
      </div>
      {subscriptions.length === 0 ? (
        <p className="muted">No subscriptions yet.</p>
      ) : (
        <div className="subscription-admin-list">
          {subscriptions.map((subscription) => {
            const busy = action?.endsWith(subscription.subscription_id || "") || false;
            const suspended = subscription.status === "suspended";
            return (
              <div className="subscription-admin-row" key={subscription.subscription_id}>
                <div>
                  <strong>#{subscription.account_bucket || "unknown"}</strong>
                  <span>
                    {formatSubscriptionStatus(subscription.status)} / {subscription.provider} / {subscription.plan_key}
                  </span>
                  <p>
                    {subscription.provider_status ? `${subscription.provider_status} / ` : ""}
                    {subscription.current_period_end
                      ? `renews ${formatDateTime(subscription.current_period_end)}`
                      : "no renewal date"}
                  </p>
                </div>
                <div className="subscription-admin-actions">
                  <button
                    className="button compact button-secondary"
                    disabled={busy}
                    onClick={() => void onAction("sync", subscription.subscription_id)}
                  >
                    Sync
                  </button>
                  <button
                    className="button compact button-secondary"
                    disabled={busy}
                    onClick={() =>
                      void onAction(suspended ? "unsuspend" : "suspend", subscription.subscription_id)
                    }
                  >
                    {suspended ? "Unsuspend" : "Suspend"}
                  </button>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

function formatMoney(amount: string | undefined, currency: string | undefined): string {
  const numeric = Number(amount || 0);
  if (!Number.isFinite(numeric)) {
    return `${amount || "0"} ${currency || ""}`.trim();
  }
  return new Intl.NumberFormat(undefined, {
    style: "currency",
    currency: currency || "USD",
    maximumFractionDigits: 2,
  }).format(numeric);
}

function UsageMeter({ className, fraction }: { className: string; fraction: number }) {
  return (
    <div className={className} aria-hidden="true">
      <span style={{ width: `${fraction * 100}%` }} />
    </div>
  );
}

function ToolUsage({ tools }: { tools: AdminToolStats[] }) {
  const max = Math.max(1, ...tools.map((tool) => tool.call_count || 0));
  if (tools.length === 0) {
    return <p className="muted">No tool calls in this period.</p>;
  }
  return (
    <div className="tool-usage-list">
      {tools.map((tool) => {
        const count = tool.call_count || 0;
        return (
          <div className="tool-usage-row" key={`${tool.tool_category}-${tool.tool_name}`}>
            <div>
              <strong>{formatLabel(tool.tool_name)}</strong>
              <span>
                {formatLabel(tool.tool_category, "Other")} / last used {formatDateTime(tool.last_used_at)}
              </span>
            </div>
            <UsageMeter className="tool-usage-meter" fraction={count / max} />
            <p>
              {formatCount(count)} calls / {formatCount(tool.successful_calls)} ok /{" "}
              {formatCount(tool.failed_calls)} failed / {formatPercent(tool.success_rate)} success
              / avg {formatDurationMs(tool.average_duration_ms)}
            </p>
          </div>
        );
      })}
    </div>
  );
}

function ToolAccountTypes({
  accountTypes,
}: {
  accountTypes: AdminToolAccountTypeStats[];
}) {
  const max = Math.max(1, ...accountTypes.map((accountType) => accountType.call_count || 0));
  if (accountTypes.length === 0) {
    return <p className="muted">No tool calls by account type in this period.</p>;
  }
  return (
    <div className="tool-account-type-list">
      {accountTypes.map((accountType) => {
        const count = accountType.call_count || 0;
        return (
          <div
            className="tool-account-type-row"
            key={String(accountType.is_premium)}
          >
            <div>
              <strong>{accountType.is_premium ? "Paid" : "Free"}</strong>
              <span>{accountType.is_premium ? "Premium accounts" : "Free accounts"}</span>
            </div>
            <UsageMeter className="tool-account-type-meter" fraction={count / max} />
            <p>
              {formatCount(count)} calls / {formatCount(accountType.active_users)} users /{" "}
              {formatPercent(accountType.success_rate)} success /{" "}
              {formatPercent(accountType.percentage)} of tool volume
            </p>
          </div>
        );
      })}
    </div>
  );
}

function SenderUsage({ senders }: { senders: AdminSenderStats[] }) {
  const max = Math.max(1, ...senders.map((sender) => sender.message_count || 0));
  if (senders.length === 0) {
    return <p className="muted">No sender buckets in this period.</p>;
  }
  return (
    <div className="sender-usage-list">
      {senders.map((sender) => {
        const count = sender.message_count || 0;
        return (
          <div className="sender-usage-row" key={sender.account_key_hash}>
            <div>
              <strong>#{sender.account_bucket || "unknown"}</strong>
              <span title={sender.account_key_hash}>
                Last seen {formatDateTime(sender.last_seen_at)}
              </span>
            </div>
            <UsageMeter className="sender-usage-meter" fraction={count / max} />
            <p>
              {formatCount(count)} messages / {formatPercent(sender.percentage)} of volume /{" "}
              {modelSummary(sender.models?.slice(0, 2), "No model mix")}
            </p>
          </div>
        );
      })}
    </div>
  );
}

function RateLimitUsage({ usages }: { usages: AdminRateLimitUsage[] }) {
  if (usages.length === 0) {
    return <p className="muted">No rate-limit usage in the current monthly window.</p>;
  }
  return (
    <div className="rate-limit-usage-list">
      {usages.map((usage) => (
        <div className="rate-limit-usage-row" key={`${usage.limit_key}-${usage.scope_key}`}>
          <div>
            <strong>#{usage.account_bucket || "unknown"}</strong>
            <span>
              {usage.is_premium ? "Paid" : "Free"} / resets {formatDateTime(usage.window_end)}
            </span>
          </div>
          <UsageMeter
            className="rate-limit-usage-meter"
            fraction={Math.max(usage.percentage || 0, minimumVisibleFraction)}
          />
          <p>
            {formatCount(usage.used)} of {formatCount(usage.limit)} used /{" "}
            {formatCount(usage.remaining)} remaining
          </p>
        </div>
      ))}
    </div>
  );
}

function Timeline({ buckets }: { buckets: AdminStatsBucket[] }) {
  const max = Math.max(1, ...buckets.map((bucket) => bucket.message_count || 0));
  if (buckets.length === 0) {
    return <p className="muted">No timeline buckets available.</p>;
  }
  return (
    <div className="timeline-list">
      {buckets.map((bucket) => {
        const count = bucket.message_count || 0;
        return (
          <div className="timeline-row" key={`${bucket.bucket_start}-${bucket.bucket_end}`}>
            <time>{formatDateTime(bucket.bucket_start, bucketDateFormat)}</time>
            <UsageMeter className="timeline-bar" fraction={count / max} />
            <strong>{formatCount(count)}</strong>
            <small>{modelSummary(bucket.models, "No messages")}</small>
          </div>
        );
      })}
    </div>
  );
}

function applyPreset(
  hours: number,
  setFromInput: (value: string) => void,
  setToInput: (value: string) => void,
) {
  const to = new Date();
  const from = new Date(to.getTime() - hours * 60 * 60 * 1000);
  setFromInput(toLocalInputValue(from));
  setToInput(toLocalInputValue(to));
}

function toLocalInputValue(date: Date): string {
  const local = new Date(date.getTime() - date.getTimezoneOffset() * 60_000);
  return local.toISOString().slice(0, 16);
}

function toIso(value: string): string {
  return new Date(value).toISOString();
}

function formatPercent(value: number | undefined): string {
  return `${Math.round((value || 0) * 100)}%`;
}

function formatDurationMs(value: number | undefined): string {
  if (!value || value < 1) {
    return "0 ms";
  }
  if (value < 1000) {
    return `${Math.round(value)} ms`;
  }
  return `${(value / 1000).toFixed(1)} s`;
}

function identitySummary(account: AdminBlockedAccountItem): string {
  const identities = (account.identities || [])
    .slice(0, 3)
    .map((identity) => `${formatLabel(identity.type)}: ${identity.identifier}`);
  if (account.website_email) {
    identities.unshift(`Website: ${account.website_email}`);
  }
  return identities.length === 0 ? account.account_id || "No linked identities" : identities.join(" / ");
}

function modelSummary(models: AdminBucketModelStats[] | undefined, fallback: string): string {
  if (!models?.length) return fallback;
  return models
    .map((model) => `${model.model_label}: ${formatCount(model.message_count)}`)
    .join(" / ");
}
