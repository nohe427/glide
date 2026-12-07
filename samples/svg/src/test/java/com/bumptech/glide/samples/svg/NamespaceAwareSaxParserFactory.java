package com.bumptech.glide.samples.svg;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.SAXException;
import org.xml.sax.SAXNotRecognizedException;
import org.xml.sax.SAXNotSupportedException;

/**
 * Namespace-aware {@link SAXParserFactory} matching Android's runtime {@code ExpatSAXParserFactory}
 * default so {@code androidsvg:1.2.1} receives populated element {@code localName} values under
 * OpenJDK.
 */
public final class NamespaceAwareSaxParserFactory extends SAXParserFactory {
  private static final String SAX_FACTORY_PROPERTY = "javax.xml.parsers.SAXParserFactory";
  private static final String DEFAULT_JDK_SAX_FACTORY =
      "com.sun.org.apache.xerces.internal.jaxp.SAXParserFactoryImpl";

  private static volatile String defaultFactoryClassName;

  private final SAXParserFactory delegate;

  /** Creates a namespace-aware {@link SAXParserFactory} delegating to the OpenJDK factory. */
  public NamespaceAwareSaxParserFactory() {
    String delegateName =
        defaultFactoryClassName != null ? defaultFactoryClassName : DEFAULT_JDK_SAX_FACTORY;
    delegate = SAXParserFactory.newInstance(delegateName, null);
    delegate.setNamespaceAware(true);
    setNamespaceAware(true);
  }

  static String install() {
    String previous = System.getProperty(SAX_FACTORY_PROPERTY);
    if (!NamespaceAwareSaxParserFactory.class.getName().equals(previous)) {
      defaultFactoryClassName = SAXParserFactory.newInstance().getClass().getName();
    }
    System.setProperty(SAX_FACTORY_PROPERTY, NamespaceAwareSaxParserFactory.class.getName());
    return previous;
  }

  static void restore(String previous) {
    if (previous == null) {
      System.clearProperty(SAX_FACTORY_PROPERTY);
    } else {
      System.setProperty(SAX_FACTORY_PROPERTY, previous);
    }
  }

  @Override
  public SAXParser newSAXParser() throws ParserConfigurationException, SAXException {
    return delegate.newSAXParser();
  }

  @Override
  public void setFeature(String name, boolean value)
      throws ParserConfigurationException, SAXNotRecognizedException, SAXNotSupportedException {
    delegate.setFeature(name, value);
  }

  @Override
  public boolean getFeature(String name)
      throws ParserConfigurationException, SAXNotRecognizedException, SAXNotSupportedException {
    return delegate.getFeature(name);
  }
}
