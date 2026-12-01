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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mycore.common.config.MCRConfiguration2;

class MIRMailerWithFileStartupHandlerTest {

    private static final String MAX_FILE_SIZE = "MIR.MailerWithFileServlet.MaxFileSize";

    private static final String MAX_REQUEST_SIZE = "MIR.MailerWithFileServlet.MaxRequestSize";

    @BeforeEach
    void setUp() {
        MCRConfiguration2.set(MAX_FILE_SIZE, "1024");
        MCRConfiguration2.set(MAX_REQUEST_SIZE, "2048");
    }

    @AfterEach
    void tearDown() {
        MCRConfiguration2.set(MAX_FILE_SIZE, (String) null);
        MCRConfiguration2.set(MAX_REQUEST_SIZE, (String) null);
    }

    @Test
    void startUpIgnoresMissingServletContext() {
        assertDoesNotThrow(() -> new MIRMailerWithFileStartupHandler().startUp(null));
    }

    @Test
    void startUpHandlesAlreadyRegisteredServlet() {
        final ServletContext context = (ServletContext) Proxy.newProxyInstance(
            ServletContext.class.getClassLoader(), new Class<?>[] { ServletContext.class },
            (proxy, method, args) -> null);
        assertDoesNotThrow(() -> new MIRMailerWithFileStartupHandler().startUp(context));
    }

    @Test
    void startUpRegistersServletWithLimits() {
        final List<String> calls = new ArrayList<>();
        final List<MultipartConfigElement> configs = new ArrayList<>();
        new MIRMailerWithFileStartupHandler().startUp(context(calls, configs));
        assertEquals(List.of("addServlet", "setMultipartConfig", "addMapping"), calls);
        assertEquals(1024L, configs.get(0).getMaxFileSize());
        assertEquals(2048L, configs.get(0).getMaxRequestSize());
    }

    @Test
    void startUpDoesNotRegisterServletWithInvalidLimit() {
        MCRConfiguration2.set(MAX_FILE_SIZE, "50MB");
        final List<String> calls = new ArrayList<>();
        assertThrows(RuntimeException.class,
            () -> new MIRMailerWithFileStartupHandler().startUp(context(calls, new ArrayList<>())));
        assertEquals(List.of(), calls);
    }

    private static ServletContext context(List<String> calls, List<MultipartConfigElement> configs) {
        final ServletRegistration.Dynamic registration = (ServletRegistration.Dynamic) Proxy.newProxyInstance(
            ServletRegistration.Dynamic.class.getClassLoader(), new Class<?>[] { ServletRegistration.Dynamic.class },
            (proxy, method, args) -> {
                calls.add(method.getName());
                if ("setMultipartConfig".equals(method.getName())) {
                    configs.add((MultipartConfigElement) args[0]);
                }
                return null;
            });
        return (ServletContext) Proxy.newProxyInstance(ServletContext.class.getClassLoader(),
            new Class<?>[] { ServletContext.class }, (proxy, method, args) -> {
                if ("addServlet".equals(method.getName())) {
                    calls.add(method.getName());
                    return registration;
                }
                return null;
            });
    }
}
