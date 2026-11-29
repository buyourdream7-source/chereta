# Chereta: government-readiness review (28 Nov 2026)

## Done in the code
- Security headers: CSP (no inline scripts), X-Frame-Options DENY, nosniff, Referrer-Policy, Permissions-Policy, HSTS (when COOKIE_SECURE=1).
- Passwords hashed with scrypt; HttpOnly + SameSite cookie; CSRF header; rate limiting; shorter sessions for staff; audit log; ban/forfeit rules enforced server-side.
- Accessibility basics: html lang, skip link, focus rings, labels, alt text, aria-live messages, reduced-motion respected, zoom not blocked, light/dark.
- Plain presentation: no decorative animation.
- English and Amharic.

## Gaps before official use (not code-only)
1. Formal approval: Commission confirms the directive (5% vs 30% bid security) and signs off the rules.
2. Hosting/data: Railway is foreign cloud hosting. Government data-residency or ICT rules (INSA) may require local hosting; INSA security assessment/penetration test is likely required.
3. Fonts load from Google Fonts. Self-host Inter/Noto Sans Ethiopic for privacy and offline resilience.
4. PostgreSQL: set up automated backups (pg_dump or managed PITR) and a staging copy. Use a managed or replicated Postgres for high availability.
5. Admin login has no 2FA; add it for Commission and branch staff.
6. Privacy: publish a privacy notice and terms (personal data, TIN, licence); check Ethiopia's Personal Data Protection Proclamation obligations with legal counsel.
7. Payment is manual verification (receipt + CPO/cheque); VAT and CIF/FOB valuation not built.
8. Accessibility: automated and keyboard checks only; a full WCAG 2.1 AA audit with a screen reader is still needed.
9. Domain: use an official domain (e.g. under .gov.et) with HTTPS.
