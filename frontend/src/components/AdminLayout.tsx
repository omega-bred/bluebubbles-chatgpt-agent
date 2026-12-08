import type { ReactNode } from "react";

import { ADMIN_ROLE } from "../auth/keycloak";
import type { AuthState } from "../auth/useKeycloak";
import { AuthGate } from "./AuthGate";
import { CenteredMessage } from "./CenteredMessage";
import { SiteNav } from "./SiteNav";

const pages = {
  statistics: { loading: "Loading admin", login: "Admin statistics", title: "Agent statistics" },
  feedback: { loading: "Loading feedback", login: "Admin feedback", title: "Feedback inbox" },
};

type AdminLayoutProps = {
  auth: AuthState;
  page: keyof typeof pages;
  summary: string;
  children: ReactNode;
};

export function AdminLayout({ auth, page, summary, children }: AdminLayoutProps) {
  const { loading, login, title } = pages[page];
  if (!auth.ready) {
    return <CenteredMessage title={loading} body="Getting your session ready." />;
  }
  if (!auth.authenticated) {
    return <AuthGate title={login} />;
  }
  if (!auth.admin) {
    return (
      <CenteredMessage
        title="Admin access required"
        body={`Sign in with an account that has ${ADMIN_ROLE}.`}
      />
    );
  }

  return (
    <div className="account-shell admin-shell">
      <SiteNav auth={auth} />
      <main className="account-main admin-main">
        <section className="account-heading admin-heading">
          <p className="eyebrow">Admin</p>
          <h1>{title}</h1>
          <p>{summary}</p>
          <nav className="admin-page-nav" aria-label="Admin pages">
            <a className={page === "statistics" ? "active" : undefined} href="/admin">
              Statistics
            </a>
            <a className={page === "feedback" ? "active" : undefined} href="/admin/feedback">
              Feedback
            </a>
          </nav>
        </section>
        {children}
      </main>
    </div>
  );
}

export function MetricTile({ label, value }: { label: string; value: string }) {
  return (
    <article className="metric-tile">
      <span>{label}</span>
      <strong>{value}</strong>
    </article>
  );
}

export function RefreshButton({ loading, onRefresh }: { loading: boolean; onRefresh: () => void }) {
  return (
    <button className="button button-primary" disabled={loading} onClick={onRefresh}>
      {loading ? "Refreshing" : "Refresh"}
    </button>
  );
}
