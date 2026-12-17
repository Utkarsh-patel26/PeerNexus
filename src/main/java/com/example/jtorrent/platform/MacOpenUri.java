package com.example.jtorrent.platform;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;

/**
 * macOS gives a clicked {@code peernexus://} link to the running application as an event, not as an argument. This asks
 * for that event through {@code java.awt.Desktop}, by name, so that nothing of the window toolkit is linked into the
 * program (the native executable has none).
 */
public final class MacOpenUri {

  private MacOpenUri() {
  }

  /**
   * Ask to be told of links opened by the system.
   *
   * @param onLink called with each link
   * @return true when the system will deliver them, false when it has no such event (every system but macOS)
   */
  public static boolean install(Consumer<String> onLink) {
    return install(onLink, System.getProperty("os.name", ""), Class::forName);
  }

  /** What a class lookup does, so that a test can see which classes were asked for. */
  interface Classes {
    Class<?> named(String name) throws ClassNotFoundException;
  }

  static boolean install(Consumer<String> onLink, String osName, Classes classes) {
    // Only macOS has the event. Asking java.awt.Desktop anywhere else loads the window toolkit's native library, which in
    // the native executable is a fatal error that no catch can stop (seen on Linux: "Could not allocate library name").
    if (!osName.toLowerCase(java.util.Locale.ROOT).contains("mac")) {
      return false;
    }
    try {
      Class<?> desktopClass = classes.named("java.awt.Desktop");
      if (!(boolean) desktopClass.getMethod("isDesktopSupported").invoke(null)) {
        return false;
      }
      Object desktop = desktopClass.getMethod("getDesktop").invoke(null);
      Class<?> action = classes.named("java.awt.Desktop$Action");
      Object openUri = action.getField("APP_OPEN_URI").get(null);
      if (!(boolean) desktopClass.getMethod("isSupported", action).invoke(desktop, openUri)) {
        return false;
      }
      Class<?> handlerClass = classes.named("java.awt.desktop.OpenURIHandler");
      InvocationHandler forward = (Object proxy, Method method, Object[] arguments) -> {
        if (method.getName().equals("openURI") && arguments != null && arguments.length == 1) {
          Object uri = arguments[0].getClass().getMethod("getURI").invoke(arguments[0]);
          onLink.accept(String.valueOf(uri));
        }
        return null;
      };
      Object handler = Proxy.newProxyInstance(handlerClass.getClassLoader(), new Class<?>[] {handlerClass}, forward);
      desktopClass.getMethod("setOpenURIHandler", handlerClass).invoke(desktop, handler);
      return true;
    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
      return false;
    }
  }
}
