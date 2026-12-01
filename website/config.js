// Deploy-time settings. The Pages workflow overwrites this file from the
// TURN_CREDENTIALS_URL repository variable (the turn-proxy Worker's /ice URL).
// It is not a secret, but leave it empty here so local runs stay STUN-only.
window.AEGIS_CONFIG = { turnCredentialsUrl: "" };
