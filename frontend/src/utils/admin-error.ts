import { isAxiosError } from "axios";

import { ADMIN_ROLE } from "../auth/keycloak";

export function adminError(error: unknown, fallback: string) {
  const status = isAxiosError(error) ? error.response?.status : undefined;
  const message =
    status === 403
      ? `Your token is missing the ${ADMIN_ROLE} role.`
      : error instanceof Error
        ? error.message
        : fallback;
  return { status: status ?? 0, message };
}
