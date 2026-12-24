import type { Context } from "hono";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import type { AppVariables, Env } from "../types.ts";

export function apiError(
  c: Context<{ Bindings: Env; Variables: AppVariables }>,
  status: ContentfulStatusCode,
  code: string,
  message: string,
) {
  return c.json(
    {
      error: {
        code,
        message,
        request_id: c.get("requestId"),
      },
    },
    status,
  );
}
