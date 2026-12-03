package au.org.aodn.ogcapi.server.core.mapper;

import au.org.aodn.ogcapi.features.model.Collection;
import au.org.aodn.stac.model.StacCollectionModel;
import org.mapstruct.Mapper;
import org.geotools.api.filter.Filter;
import org.springframework.stereotype.Service;

@Service
@Mapper(componentModel = "spring")
public abstract class StacToCollection implements Converter<StacCollectionModel, Collection> {

    @Override
    public Collection convert(StacCollectionModel model, Filter param) {
        return getCollection(model, null);
    }
}
