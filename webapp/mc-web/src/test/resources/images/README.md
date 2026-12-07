WebP samples for `DesignImageScalerTest` (MCO-645), from Google's WebP gallery
(https://developers.google.com/speed/webp/gallery1 and gallery2): one lossy, one lossy with
alpha, one lossless with alpha. They prove the TwelveMonkeys reader is on the classpath and
decodes each encoding; the JDK cannot make a WebP, so they cannot be generated in the test.
