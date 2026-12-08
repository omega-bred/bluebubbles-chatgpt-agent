import { login, register } from "../auth/keycloak";
import { signedOut } from "../auth/useKeycloak";
import { trackEvent } from "../services/analytics";
import { SiteNav } from "./SiteNav";

export function AuthGate({ title }: { title: string }) {
  return (
    <div className="account-shell">
      <SiteNav auth={signedOut} />
      <main className="account-main narrow">
        <section className="account-heading">
          <p className="eyebrow">Your BlueChat account</p>
          <h1>{title}</h1>
          <p>Log in or create an account to manage linked BlueChat senders.</p>
          <div className="hero-actions">
            <button
              className="button button-primary"
              onClick={() => {
                trackEvent("web_auth_login_start", { source: "auth_gate" });
                void login();
              }}
            >
              Log in
            </button>
            <button
              className="button button-secondary"
              onClick={() => {
                trackEvent("web_auth_register_start", { source: "auth_gate" });
                void register();
              }}
            >
              Sign up
            </button>
          </div>
        </section>
      </main>
    </div>
  );
}
