// SPDX-License-Identifier: Apache-2.0
package com.modcron.nodes.bluetooth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.modcron.nodes.bluetooth.bluez.StandInBluez;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The plugin jar as built: its licences and descriptor, every bundled class relocated, and the
 * relocated D-Bus code still talking to BlueZ by BlueZ's own names (a stand-in daemon and
 * bluetoothd, running the unrelocated library from the test class path, on the other end).
 */
class JarContentsIT {
  static final Path JAR = Path.of(System.getProperty("plugin.jar"));

  @Test
  void licencesDescriptorAndRelocation() throws IOException {
    try (JarFile jar = new JarFile(JAR.toFile())) {
      List<String> names = jar.stream().map(e -> e.getName()).collect(Collectors.toList());
      assertThat(names).contains("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/LICENSES/dbus-java-MIT.txt", "META-INF/LICENSES/slf4j-MIT.txt");
      assertThat(names).contains("META-INF/modcron/node-api-version");
      assertThat(names).filteredOn(n -> n.endsWith(".class"))
          .allMatch(n -> n.startsWith("com/modcron/nodes/bluetooth/") || n.startsWith("com/modcron/bluetooth/shaded/"), "relocated");
      assertThat(names).noneMatch(n -> n.endsWith("module-info.class"));
      assertThat(names)
          .contains("META-INF/services/com.modcron.bluetooth.shaded.dbus.spi.transport.ITransportProvider");
      // dbus-java's sign-in reads the user number through ProcUid, never the JDK's UnixSystem (which
      // fails for a container user without a passwd entry)
      for (var e : java.util.Collections.list(jar.entries())) {
        if (!e.getName().endsWith(".class")) continue;
        byte[] b = jar.getInputStream(e).readAllBytes();
        assertThat(new String(b, java.nio.charset.StandardCharsets.ISO_8859_1))
            .as(e.getName())
            .doesNotContain("com/sun/security/auth/module/UnixSystem");
      }
      try (var in = jar.getInputStream(jar.getEntry("com/modcron/bluetooth/shaded/dbus/connections/SASL.class"))) {
        assertThat(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1))
            .contains("com/modcron/nodes/bluetooth/bluez/ProcUid");
      }
      assertThat(jar.getManifest().getMainAttributes().getValue("Modcron-Plugin-Id")).isEqualTo("modcron-nodes-bluetooth");
      assertThat(jar.getManifest().getMainAttributes().getValue("Modcron-Node-API-Version")).isNull();
    }
  }

  /** Loads the plugin's own and bundled classes from the jar alone, the rest from the test's loader. */
  static final class PluginLoader extends URLClassLoader {
    PluginLoader(URL jar) {
      super(new URL[] {jar}, JarContentsIT.class.getClassLoader());
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (name.startsWith("com.modcron.nodes.bluetooth.") || name.startsWith("com.modcron.bluetooth.shaded.")) {
        synchronized (getClassLoadingLock(name)) {
          Class<?> c = findLoadedClass(name);
          if (c == null) c = findClass(name);
          if (resolve) resolveClass(c);
          return c;
        }
      }
      return super.loadClass(name, resolve);
    }

    @Override
    public URL getResource(String name) {
      URL u = findResource(name);
      return u != null ? u : super.getResource(name);
    }

    @Override
    public java.util.Enumeration<URL> getResources(String name) throws IOException {
      return findResources(name);
    }
  }

  @Test
  void theRelocatedDiscoveryTalksToBluezByItsRealNames() throws Exception {
    try (StandInBluez host = new StandInBluez();
        PluginLoader loader = new PluginLoader(JAR.toUri().toURL())) {
      host.startBluez();
      Class<?> key = loader.loadClass("com.modcron.nodes.bluetooth.bluez.Discovery$Key");
      Class<?> listener = loader.loadClass("com.modcron.nodes.bluetooth.bluez.Discovery$Listener");
      Class<?> discoveries = loader.loadClass("com.modcron.nodes.bluetooth.bluez.Discoveries");
      List<String> heard = new CopyOnWriteArrayList<>();
      List<String> trouble = new CopyOnWriteArrayList<>();
      Object l =
          Proxy.newProxyInstance(
              loader,
              new Class<?>[] {listener},
              (proxy, m, args) -> {
                switch (m.getName()) {
                  case "equals" -> {
                    return proxy == args[0];
                  }
                  case "hashCode" -> {
                    return System.identityHashCode(proxy);
                  }
                  case "toString" -> {
                    return "listener";
                  }
                  case "advert" -> heard.add(String.valueOf(args[0].getClass().getMethod("address").invoke(args[0])));
                  case "status" -> trouble.add(String.valueOf(args[0]));
                  default -> {}
                }
                return null;
              });
      Method join = discoveries.getMethod("join", key, boolean.class, Duration.class, listener);
      Object k = key.getConstructor(String.class, String.class).newInstance(host.address, "hci0");
      AutoCloseable membership = (AutoCloseable) join.invoke(null, k, true, Duration.ofMinutes(5), l);
      try {
        try {
          await().atMost(Duration.ofSeconds(15)).until(() -> trouble.contains("null"));
        } catch (RuntimeException e) {
          throw new AssertionError("statuses: " + trouble, e);
        }
        host.deviceAdded("D0:11:22:33:44:55", -60, Map.of(0x004C, new byte[] {2, 0x15}));
        await().atMost(Duration.ofSeconds(10)).until(() -> heard.contains("D0:11:22:33:44:55"));
      } finally {
        membership.close();
      }
      assertThat(trouble).doesNotContain("starting again");
    }
  }
}
