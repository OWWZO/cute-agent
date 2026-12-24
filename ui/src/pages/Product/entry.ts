import { ROUTES, buildLoginPath } from "@/router/routes";

export function buildProductEntry(signedIn: boolean) {
  return signedIn ? ROUTES.HOME : buildLoginPath(ROUTES.HOME);
}
