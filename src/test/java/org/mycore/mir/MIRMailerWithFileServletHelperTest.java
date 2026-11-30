/*
 * This file is part of ***  M y C o R e  ***
 * See https://www.mycore.de/ for details.
 *
 * MyCoRe is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * MyCoRe is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with MyCoRe.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.mycore.mir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;

class MIRMailerWithFileServletHelperTest {

    @Test
    void buildErrorRedirectUrlAddsErrorAndFields() {
        final Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("name", List.of("Jane Doe"));
        fields.put("mail", List.of("jane@example.org"));
        final String url = MIRMailerWithFileServletHelper.buildErrorRedirectUrl("https://host/form.xml", "captcha",
            fields, 4000);
        assertEquals("https://host/form.xml?error=captcha&restore=complete&name=Jane%20Doe&mail=jane%40example.org",
            url);
    }

    @Test
    void buildErrorRedirectUrlRepeatsParametersWithSeveralValues() {
        final Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("license", List.of("CC BY, 4.0", "CC0"));
        final String url = MIRMailerWithFileServletHelper.buildErrorRedirectUrl("https://host/form.xml", "mail",
            fields, 4000);
        assertEquals("https://host/form.xml?error=mail&restore=complete&license=CC%20BY%2C%204.0&license=CC0", url);
    }

    @Test
    void buildErrorRedirectUrlOmitsRestoreWithoutFields() {
        final String url = MIRMailerWithFileServletHelper.buildErrorRedirectUrl(
            "https://host/form.xml?error=captcha&restore=complete&name=Old", "attachment", Map.of(), 4000);
        assertEquals("https://host/form.xml?name=Old&error=attachment", url);
    }

    @Test
    void buildErrorRedirectUrlReplacesParametersOfPreviousAttempt() {
        final Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("name", List.of("New"));
        final String url = MIRMailerWithFileServletHelper.buildErrorRedirectUrl(
            "https://host/form.xml?lang=de&error=captcha&restore=complete&name=Old", "mail", fields, 4000);
        assertEquals("https://host/form.xml?lang=de&error=mail&restore=complete&name=New", url);
    }

    @Test
    void buildErrorRedirectUrlKeepsOtherParametersAfterError() {
        final Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("name", List.of("New"));
        final String url = MIRMailerWithFileServletHelper.buildErrorRedirectUrl(
            "https://host/form.xml?error=captcha&name=Old&XSL.Style=foo", "mail", fields, 4000);
        assertEquals("https://host/form.xml?XSL.Style=foo&error=mail&restore=complete&name=New", url);
    }

    @Test
    void buildErrorRedirectUrlKeepsMalformedParameters() {
        final String url = MIRMailerWithFileServletHelper.buildErrorRedirectUrl(
            "https://host/form.xml?x%=1&error=captcha", "mail", Map.of(), 4000);
        assertEquals("https://host/form.xml?x%=1&error=mail", url);
    }

    @Test
    void buildErrorRedirectUrlMarksSkippedFields() {
        final Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("abstract", List.of("x".repeat(5000)));
        fields.put("comment", List.of("short"));
        final String url = MIRMailerWithFileServletHelper.buildErrorRedirectUrl("https://host/form.xml", "mail",
            fields, 4000);
        assertEquals("https://host/form.xml?error=mail&restore=truncated&comment=short", url);
        assertTrue(url.length() <= 4000);
    }

    @Test
    void buildErrorRedirectUrlStaysWithinMaxLength() {
        final Map<String, List<String>> fields = new LinkedHashMap<>();
        fields.put("a", List.of("x".repeat(10)));
        final String base = "https://host/form.xml";
        final int length = (base + "?error=mail&restore=complete&a=" + "x".repeat(10)).length();
        assertTrue(MIRMailerWithFileServletHelper.buildErrorRedirectUrl(base, "mail", fields, length + 1)
            .endsWith("restore=complete&a=xxxxxxxxxx"));
        assertEquals(base + "?error=mail&restore=truncated",
            MIRMailerWithFileServletHelper.buildErrorRedirectUrl(base, "mail", fields, length - 1));
    }

    @Test
    void encodeUriComponentEncodesLikeJavaScript() {
        assertEquals("a%20b%26c!'()~", MIRMailerWithFileServletHelper.encodeUriComponent("a b&c!'()~"));
    }

    @Test
    void isDisallowedDomainMatchesDomainAndSubdomains() {
        final Set<String> domains = Set.of("example.com");
        assertTrue(MIRMailerWithFileServletHelper.isDisallowedDomain("a@example.com", domains));
        assertTrue(MIRMailerWithFileServletHelper.isDisallowedDomain("a@Mail.Example.COM ", domains));
        assertFalse(MIRMailerWithFileServletHelper.isDisallowedDomain("a@notexample.com", domains));
        assertFalse(MIRMailerWithFileServletHelper.isDisallowedDomain("a@example.org", domains));
    }

    @Test
    void isDisallowedDomainHandlesAddressForms() {
        final Set<String> domains = Set.of("example.com");
        assertTrue(MIRMailerWithFileServletHelper.isDisallowedDomain("Spam <x@example.com>", domains));
        assertTrue(MIRMailerWithFileServletHelper.isDisallowedDomain("x@example.com (comment)", domains));
        assertTrue(MIRMailerWithFileServletHelper.isDisallowedDomain("x@example.com.", domains));
    }

    @Test
    void hasMultipartErrorIgnoresNonMultipartRequests() throws Exception {
        assertFalse(MIRMailerWithFileServletHelper.hasMultipartError(request("application/x-www-form-urlencoded",
            null)));
        assertFalse(MIRMailerWithFileServletHelper.hasMultipartError(request(null, null)));
    }

    @Test
    void hasMultipartErrorDetectsFailedParsing() throws Exception {
        assertTrue(MIRMailerWithFileServletHelper.hasMultipartError(request("multipart/form-data; boundary=x",
            new IllegalStateException("too large"))));
    }

    @Test
    void hasMultipartErrorDetectsBrokenBody() throws Exception {
        assertTrue(MIRMailerWithFileServletHelper.hasMultipartError(request("multipart/form-data; boundary=x",
            new IOException("truncated"))));
    }

    @Test
    void hasMultipartErrorAcceptsParsedMultipartRequests() throws Exception {
        assertFalse(MIRMailerWithFileServletHelper.hasMultipartError(request("multipart/form-data; boundary=x",
            null)));
    }

    private static HttpServletRequest request(String contentType, Exception partsException) {
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
            new Class<?>[] { HttpServletRequest.class }, (proxy, method, args) -> switch (method.getName()) {
                case "getContentType" -> contentType;
                case "getParts" -> {
                    if (partsException != null) {
                        throw partsException;
                    }
                    yield List.of();
                }
                default -> null;
            });
    }
}
