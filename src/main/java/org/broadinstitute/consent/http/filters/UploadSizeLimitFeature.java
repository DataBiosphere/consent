package org.broadinstitute.consent.http.filters;

import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.DynamicFeature;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.FeatureContext;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataParam;

/**
 * Gives each {@link UploadSizeLimited} endpoint a {@link UploadSizeLimitFilter} with its limit: the
 * endpoint's own, or the configured default.
 */
public class UploadSizeLimitFeature implements DynamicFeature {

  private static final Set<Class<?>> STREAMED_PARAMETERS =
      Set.of(InputStream.class, FormDataContentDisposition.class, FormDataBodyPart.class);

  private final long defaultMaxBytes;

  public UploadSizeLimitFeature(long defaultMaxBytes) {
    this.defaultMaxBytes = defaultMaxBytes;
  }

  @Override
  public void configure(ResourceInfo resourceInfo, FeatureContext context) {
    UploadSizeLimited limited =
        resourceInfo.getResourceMethod().getAnnotation(UploadSizeLimited.class);
    if (limited != null) {
      long maxBytes = limited.maxBytes() > 0 ? limited.maxBytes() : defaultMaxBytes;
      context.register(
          new UploadSizeLimitFilter(
              maxBytes, MultipartLimits.DEFAULT, fieldNames(resourceInfo.getResourceMethod())),
          Priorities.USER);
    }
  }

  /** A part, its stream or its disposition, or a collection of them: nothing read whole. */
  private static boolean streamed(Type type) {
    if (type instanceof ParameterizedType parameterized
        && parameterized.getRawType() instanceof Class<?> raw
        && Collection.class.isAssignableFrom(raw)) {
      return streamed(parameterized.getActualTypeArguments()[0]);
    }
    return type instanceof Class<?> raw && STREAMED_PARAMETERS.contains(raw);
  }

  /** The form fields the method reads whole into a value, as opposed to streaming. */
  static Set<String> fieldNames(Method method) {
    return Arrays.stream(method.getParameters())
        .filter(parameter -> parameter.isAnnotationPresent(FormDataParam.class))
        .filter(parameter -> !streamed(parameter.getParameterizedType()))
        .map(parameter -> parameter.getAnnotation(FormDataParam.class).value())
        .collect(Collectors.toUnmodifiableSet());
  }
}
