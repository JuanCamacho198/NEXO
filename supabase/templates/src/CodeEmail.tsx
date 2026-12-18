import type { CSSProperties, ReactElement, ReactNode } from 'react';
import { Body, Head, Heading, Html, Link, Preview, Text } from 'react-email';
import { footer, type EmailCopy, type Locale } from './copy';
import { ASSETS_URL, FONT, darkModeCss, light } from './theme';

interface CodeEmailProps {
  locale: Locale;
  copy: EmailCopy;
  code: string;
  email: string;
}

interface TableProps {
  children: ReactNode;
  className?: string;
  style?: CSSProperties;
  width?: string;
}

function Table({ children, width = '100%', ...rest }: TableProps): ReactElement {
  return (
    <table role="presentation" width={width} cellPadding={0} cellSpacing={0} border={0} {...rest}>
      <tbody>{children}</tbody>
    </table>
  );
}

const text: CSSProperties = { fontFamily: FONT, margin: 0 };
const small: CSSProperties = { ...text, fontSize: 14, lineHeight: '21px', color: light.muted };
const footerLink: CSSProperties = {
  fontFamily: FONT,
  color: light.link,
  fontWeight: 600,
  textDecoration: 'none',
};

function BrandRow(): ReactElement {
  return (
    <Table>
      <tr>
        <td align="left" valign="middle" style={{ padding: '0 0 10px 8px' }}>
          <picture>
            <source
              srcSet={`${ASSETS_URL}/nexo-logo-dark.png`}
              media="(prefers-color-scheme: dark)"
            />
            <img
              className="ink"
              src={`${ASSETS_URL}/nexo-logo.png`}
              alt="NEXO"
              width={136}
              height={64}
              style={{
                display: 'block',
                border: 0,
                fontFamily: FONT,
                fontSize: 28,
                lineHeight: '64px',
                fontWeight: 700,
                letterSpacing: 6,
                color: light.ink,
              }}
            />
          </picture>
        </td>
        <td
          align="right"
          valign="bottom"
          style={{ padding: '0 28px 0 0', fontSize: 0, lineHeight: 0 }}
        >
          <img
            src={`${ASSETS_URL}/book.png`}
            alt=""
            width={120}
            height={60}
            style={{ display: 'block', border: 0 }}
          />
        </td>
      </tr>
    </Table>
  );
}

function CodePanel({ code, expiry }: { code: string; expiry: string }): ReactElement {
  return (
    <Table
      className="panel"
      style={{
        backgroundColor: light.panel,
        border: `1px solid ${light.panelBorder}`,
        borderRadius: 20,
        borderCollapse: 'separate',
      }}
    >
      <tr>
        <td align="center" style={{ padding: '24px 8px 20px' }}>
          <Text
            className="ink"
            style={{
              ...text,
              fontSize: 46,
              lineHeight: '54px',
              fontWeight: 700,
              letterSpacing: 8,
              paddingLeft: 8,
              whiteSpace: 'nowrap',
              color: light.ink,
              WebkitUserSelect: 'all',
              userSelect: 'all',
            }}
          >
            {code}
          </Text>
          <Text className="muted" style={{ ...small, paddingTop: 8 }}>
            {expiry}
          </Text>
        </td>
      </tr>
    </Table>
  );
}

function Footer({ locale, copy, email }: Omit<CodeEmailProps, 'code'>): ReactElement {
  const { site, privacy, terms } = footer[locale];
  return (
    <>
      <Text
        className="muted"
        style={{ ...small, fontSize: 13, lineHeight: '20px', wordBreak: 'break-word' }}
      >
        {copy.sentToBefore}
        {email}
        {copy.sentToAfter}
      </Text>
      <Text
        className="muted"
        style={{ ...small, fontSize: 13, lineHeight: '20px', paddingTop: 10 }}
      >
        <Link className="link" href={site.href} style={footerLink}>
          {site.label}
        </Link>
        {'  ·  '}
        <Link className="link" href={privacy.href} style={footerLink}>
          {privacy.label}
        </Link>
        {'  ·  '}
        <Link className="link" href={terms.href} style={footerLink}>
          {terms.label}
        </Link>
      </Text>
    </>
  );
}

export function CodeEmail({ locale, copy, code, email }: CodeEmailProps): ReactElement {
  return (
    <Html lang={locale}>
      <Head>
        <meta name="viewport" content="width=device-width,initial-scale=1" />
        <meta name="color-scheme" content="light dark" />
        <meta name="supported-color-schemes" content="light dark" />
        <meta name="format-detection" content="telephone=no,date=no,address=no,email=no,url=no" />
        <style dangerouslySetInnerHTML={{ __html: darkModeCss }} />
      </Head>
      <Body className="page" style={{ margin: 0, padding: 0, backgroundColor: light.page }}>
        <Preview>{copy.preheader}</Preview>
        <Table className="page" style={{ backgroundColor: light.page, tableLayout: 'fixed' }}>
          <tr>
            <td align="center" style={{ padding: '28px 12px 36px' }}>
              {/* Outlook reads the width attribute; everyone else shrinks it with max-width. */}
              <Table width="560" style={{ maxWidth: '100%' }}>
                <tr>
                  <td>
                    <BrandRow />
                  </td>
                </tr>
                <tr>
                  <td
                    className="card"
                    align="left"
                    style={{
                      backgroundColor: light.card,
                      border: `1px solid ${light.cardBorder}`,
                      borderRadius: 28,
                      boxShadow: '0 12px 32px rgba(191,90,20,0.12)',
                      padding: '32px 24px 28px',
                    }}
                  >
                    <Heading
                      as="h1"
                      className="ink"
                      style={{
                        ...text,
                        fontSize: 26,
                        lineHeight: '32px',
                        fontWeight: 600,
                        letterSpacing: '-0.3px',
                        color: light.ink,
                      }}
                    >
                      {copy.title}
                    </Heading>
                    <Table width="56" style={{ margin: '14px 0 16px' }}>
                      <tr>
                        <td
                          className="accent"
                          height={4}
                          style={{
                            height: 4,
                            fontSize: 0,
                            lineHeight: 0,
                            backgroundColor: light.accent,
                            borderRadius: 4,
                          }}
                        >
                          {'\u00A0'}
                        </td>
                      </tr>
                    </Table>
                    <Text
                      className="muted"
                      style={{
                        ...text,
                        fontSize: 17,
                        lineHeight: '26px',
                        color: light.muted,
                        paddingBottom: 22,
                      }}
                    >
                      {copy.instruction}
                    </Text>
                    <CodePanel code={code} expiry={copy.expiry} />
                    <Text
                      className="muted"
                      style={{ ...small, fontSize: 15, lineHeight: '23px', paddingTop: 24 }}
                    >
                      <strong className="ink" style={{ color: light.ink, fontWeight: 600 }}>
                        {copy.notYouQuestion}
                      </strong>{' '}
                      {copy.notYouAnswer}
                    </Text>
                    <Text
                      className="muted"
                      style={{ ...small, fontSize: 15, lineHeight: '23px', paddingTop: 10 }}
                    >
                      {copy.neverShare}
                    </Text>
                  </td>
                </tr>
                <tr>
                  <td align="left" style={{ padding: '22px 24px 0' }}>
                    <Footer locale={locale} copy={copy} email={email} />
                  </td>
                </tr>
              </Table>
            </td>
          </tr>
        </Table>
      </Body>
    </Html>
  );
}
