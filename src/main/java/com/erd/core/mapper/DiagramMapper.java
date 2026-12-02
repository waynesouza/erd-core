package com.erd.core.mapper;

import com.erd.core.dto.ItemDTO;
import com.erd.core.dto.LinkDataDTO;
import com.erd.core.dto.LocationDTO;
import com.erd.core.dto.NodeDataDTO;
import com.erd.core.dto.request.CreateDiagramRequestDTO;
import com.erd.core.dto.request.DiagramDataRequestDTO;
import com.erd.core.dto.response.DiagramDataResponseDTO;
import com.erd.core.model.mongo.Diagram;
import com.erd.core.model.mongo.DiagramAttribute;
import com.erd.core.model.mongo.DiagramLink;
import com.erd.core.model.mongo.DiagramLocation;
import com.erd.core.model.mongo.DiagramNode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * Converts between the diagram exchanged with the clients (the DTOs, shaped like the GoJS model)
 * and the document stored in MongoDB. The two carry the same fields; they are kept apart so the
 * storage mapping does not leak into the REST and WebSocket contract.
 */
@Component
public class DiagramMapper {

    public Diagram toEntity(DiagramDataRequestDTO requestDto) {
        Diagram diagram = new Diagram(requestDto.getProjectId().toString());
        diagram.setNodeData(toNodes(requestDto.getNodeDataArray()));
        diagram.setLinkData(toLinks(requestDto.getLinkDataArray()));
        return diagram;
    }

    public Diagram toEntity(CreateDiagramRequestDTO requestDto) {
        return new Diagram(requestDto.getProjectId());
    }

    public DiagramDataResponseDTO toResponseDto(Diagram diagram) {
        DiagramDataResponseDTO responseDto = new DiagramDataResponseDTO(
                toNodeDtos(diagram.getNodeData()), toLinkDtos(diagram.getLinkData()));
        // The broadcast topic is derived from it: without it every update went to /topic/diagram/null.
        responseDto.setProjectId(diagram.getProjectId());
        responseDto.setRevision(diagram.getRevision());
        return responseDto;
    }

    public List<DiagramNode> toNodes(List<NodeDataDTO> nodes) {
        return mapAll(nodes, DiagramMapper::toNode);
    }

    public List<DiagramLink> toLinks(List<LinkDataDTO> links) {
        return mapAll(links, DiagramMapper::toLink);
    }

    public List<NodeDataDTO> toNodeDtos(List<DiagramNode> nodes) {
        return mapAll(nodes, DiagramMapper::toNodeDto);
    }

    public List<LinkDataDTO> toLinkDtos(List<DiagramLink> links) {
        return mapAll(links, DiagramMapper::toLinkDto);
    }

    // A missing list, from a client that left it out or a document that never had one, is an empty
    // diagram. The lists returned are mutable, as the ones Jackson builds are.
    private static <S, T> List<T> mapAll(List<S> source, Function<S, T> mapper) {
        List<T> result = new ArrayList<>();
        Objects.requireNonNullElse(source, List.<S>of()).forEach(element -> result.add(mapper.apply(element)));
        return result;
    }

    private static DiagramNode toNode(NodeDataDTO dto) {
        DiagramNode node = new DiagramNode();
        node.setId(dto.getId() == null ? null : dto.getId().toString());
        node.setKey(dto.getKey());
        node.setItems(dto.getItems() == null ? null : mapAll(dto.getItems(), DiagramMapper::toAttribute));
        node.setLocation(toLocation(dto.getLocation()));
        node.setFirstEntityId(dto.getFirstEntityId());
        node.setSecondEntityId(dto.getSecondEntityId());
        return node;
    }

    private static NodeDataDTO toNodeDto(DiagramNode node) {
        NodeDataDTO dto = new NodeDataDTO();
        dto.setId(node.getId() == null ? null : UUID.fromString(node.getId()));
        dto.setKey(node.getKey());
        dto.setItems(node.getItems() == null ? null : mapAll(node.getItems(), DiagramMapper::toItemDto));
        dto.setLocation(toLocationDto(node.getLocation()));
        dto.setFirstEntityId(node.getFirstEntityId());
        dto.setSecondEntityId(node.getSecondEntityId());
        return dto;
    }

    private static DiagramAttribute toAttribute(ItemDTO item) {
        DiagramAttribute attribute = new DiagramAttribute();
        attribute.setName(item.getName());
        attribute.setType(item.getType());
        attribute.setPk(item.getPk());
        attribute.setFk(item.getFk());
        attribute.setUnique(item.getUnique());
        attribute.setNotNull(item.getNotNull());
        attribute.setAutoIncrement(item.getAutoIncrement());
        attribute.setDefaultValue(item.getDefaultValue());
        return attribute;
    }

    private static ItemDTO toItemDto(DiagramAttribute attribute) {
        ItemDTO item = new ItemDTO();
        item.setName(attribute.getName());
        item.setType(attribute.getType());
        item.setPk(attribute.getPk());
        item.setFk(attribute.getFk());
        item.setUnique(attribute.getUnique());
        item.setNotNull(attribute.getNotNull());
        item.setAutoIncrement(attribute.getAutoIncrement());
        item.setDefaultValue(attribute.getDefaultValue());
        return item;
    }

    // A coordinate the client left out is stored as 0, where GoJS would draw the table anyway.
    private static DiagramLocation toLocation(LocationDTO location) {
        if (location == null) {
            return null;
        }
        return new DiagramLocation(Objects.requireNonNullElse(location.getX(), 0.0),
                Objects.requireNonNullElse(location.getY(), 0.0));
    }

    private static LocationDTO toLocationDto(DiagramLocation location) {
        if (location == null) {
            return null;
        }
        LocationDTO dto = new LocationDTO();
        dto.setX(location.getX());
        dto.setY(location.getY());
        return dto;
    }

    private static DiagramLink toLink(LinkDataDTO dto) {
        DiagramLink link = new DiagramLink();
        link.setId(dto.getId());
        link.setFrom(dto.getFrom());
        link.setTo(dto.getTo());
        link.setText(dto.getText());
        link.setToText(dto.getToText());
        link.setFromColumn(dto.getFromColumn());
        return link;
    }

    private static LinkDataDTO toLinkDto(DiagramLink link) {
        LinkDataDTO dto = new LinkDataDTO();
        dto.setId(link.getId());
        dto.setFrom(link.getFrom());
        dto.setTo(link.getTo());
        dto.setText(link.getText());
        dto.setToText(link.getToText());
        dto.setFromColumn(link.getFromColumn());
        return dto;
    }

}
