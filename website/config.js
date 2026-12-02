// Deploy-time settings. The Pages workflow overwrites this file from the
// TURN_CREDENTIALS_URL repository variable (the turn-proxy Worker's /ice URL).
// It is not a secret, but leave it empty here so local runs stay STUN-only.
// The staging workflow also sets peerPrefix so staging rooms use their own
// PeerJS ids. Without it, app.js uses the production prefix.
window.AEGIS_CONFIG = { turnCredentialsUrl: "" };
