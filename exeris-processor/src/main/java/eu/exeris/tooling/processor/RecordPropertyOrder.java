package eu.exeris.tooling.processor;

import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Fixes the key order of a serialized record: its components in declaration order, then every
 * property that only a method such as {@code isSaga()} gives, by name.
 *
 * <p>Jackson takes the latter in the order of {@link Class#getDeclaredMethods()}, which the JVM does
 * not specify and which depends on the classes a process loaded before. Two compiles of one source
 * could then write files that differ in the order of their keys.
 */
final class RecordPropertyOrder extends BeanSerializerModifier {

    private static final long serialVersionUID = 1L;

    @Override
    public List<BeanPropertyWriter> orderProperties(SerializationConfig config, BeanDescription description,
                                                    List<BeanPropertyWriter> properties) {
        RecordComponent[] components = description.getBeanClass().getRecordComponents();
        if (components == null) {
            return properties;
        }
        Map<String, BeanPropertyWriter> byMember = new LinkedHashMap<>();
        properties.forEach(property -> byMember.put(property.getMember().getName(), property));
        List<BeanPropertyWriter> ordered = new ArrayList<>(properties.size());
        for (RecordComponent component : components) {
            BeanPropertyWriter property = byMember.remove(component.getName());
            if (property != null) {
                ordered.add(property);
            }
        }
        byMember.values().stream().sorted(Comparator.comparing(BeanPropertyWriter::getName)).forEach(ordered::add);
        return ordered;
    }
}
