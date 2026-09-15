package org.mutterer.imagej1;

import java.util.Collections;
import java.util.List;

public interface FigureContentProvider {

    String getTypeName();

    Object[] provide(Object[] panelProperties);

    default List<ProviderProperty> getCustomProperties() {
        return Collections.emptyList();
    }
}
