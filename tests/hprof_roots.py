import collections
import pathlib
import struct
import sys

def analyze(path):
    data = pathlib.Path(path).read_bytes()
    position = data.index(b'\0') + 1
    width = struct.unpack_from('>I', data, position)[0]
    position += 12
    id_format = '>Q' if width == 8 else '>I'
    strings = {}
    names = {}
    classes = {}
    instances = []
    arrays = []
    roots = {}
    types = {2: width, 4: 1, 5: 2, 6: 4, 7: 8, 8: 1, 9: 2, 10: 4, 11: 8}
    def oid(offset):
        return struct.unpack_from(id_format, data, offset)[0]
    def u4(offset):
        return struct.unpack_from('>I', data, offset)[0]
    while position < len(data):
        tag = data[position]
        length = u4(position + 5)
        start = position + 9
        end = start + length
        position = end
        if tag == 1:
            strings[oid(start)] = data[start + width:end].decode('utf-8', 'replace')
        elif tag == 2:
            names[oid(start + 4)] = oid(start + 8 + width)
        elif tag in (12, 28):
            cursor = start
            while cursor < end:
                subtag = data[cursor]
                cursor += 1
                if subtag == 32:
                    class_id = oid(cursor)
                    superclass = oid(cursor + width + 4)
                    loader = oid(cursor + width * 2 + 4)
                    cursor += width * 7 + 8
                    constants = struct.unpack_from('>H', data, cursor)[0]
                    cursor += 2
                    for _ in range(constants):
                        value_type = data[cursor + 2]
                        cursor += 3 + types[value_type]
                    static_count = struct.unpack_from('>H', data, cursor)[0]
                    cursor += 2
                    statics = []
                    for _ in range(static_count):
                        field_name = oid(cursor)
                        value_type = data[cursor + width]
                        cursor += width + 1
                        if value_type == 2:
                            statics.append((field_name, oid(cursor)))
                        cursor += types[value_type]
                    field_count = struct.unpack_from('>H', data, cursor)[0]
                    cursor += 2
                    fields = []
                    for _ in range(field_count):
                        fields.append((oid(cursor), data[cursor + width]))
                        cursor += width + 1
                    classes[class_id] = (superclass, loader, statics, fields)
                elif subtag == 33:
                    object_id = oid(cursor)
                    class_id = oid(cursor + width + 4)
                    count = u4(cursor + width * 2 + 4)
                    cursor += width * 2 + 8
                    instances.append((object_id, class_id, cursor, count))
                    cursor += count
                elif subtag == 34:
                    object_id = oid(cursor)
                    count = u4(cursor + width + 4)
                    class_id = oid(cursor + width + 8)
                    cursor += width * 2 + 8
                    arrays.append((object_id, class_id, cursor, count))
                    cursor += count * width
                elif subtag == 35:
                    count = u4(cursor + width + 4)
                    value_type = data[cursor + width + 8]
                    cursor += width + 9 + count * types[value_type]
                elif subtag == 254:
                    cursor += 4 + width
                else:
                    sizes = {255: width, 1: width * 2, 2: width + 8, 3: width + 8, 4: width + 4, 5: width, 6: width + 4, 7: width, 8: width + 8, 137: width, 138: width, 139: width, 140: width, 141: width, 142: width + 8, 144: width}
                    if subtag not in sizes:
                        raise ValueError(f'Unsupported heap record {subtag} at {cursor}')
                    roots[oid(cursor)] = hex(subtag)
                    cursor += sizes[subtag]
    labels = {key: strings.get(value, '?') for key, value in names.items()}
    object_classes = {}
    incoming = collections.defaultdict(list)
    def edge(parent, child, label):
        if child:
            incoming[child].append((parent, label))
    for class_id, (superclass, loader, statics, fields) in classes.items():
        edge(class_id, loader, '<classloader>')
        edge(class_id, superclass, '<superclass>')
        for field_name, child in statics:
            edge(class_id, child, strings.get(field_name, '?'))
    for object_id, class_id, cursor, count in instances:
        object_classes[object_id] = class_id
        edge(object_id, class_id, '<class>')
        current = class_id
        ancestry = []
        ancestor = class_id
        while ancestor:
            ancestry.append(labels.get(ancestor))
            ancestor = classes[ancestor][0]
        while current:
            for field_name, value_type in classes[current][3]:
                include_soft = '--soft' in sys.argv and 'java/lang/ref/SoftReference' in ancestry
                if value_type == 2 and not (labels.get(current) == 'java/lang/ref/Reference' and strings.get(field_name) == 'referent' and not include_soft):
                    edge(object_id, oid(cursor), strings.get(field_name, '?'))
                cursor += types[value_type]
            current = classes[current][0]
    for object_id, class_id, cursor, count in arrays:
        object_classes[object_id] = class_id
        for index in range(count):
            edge(object_id, oid(cursor + index * width), f'[{index}]')
    def label(object_id):
        return labels.get(object_id, labels.get(object_classes.get(object_id), '?')) + '@' + hex(object_id)
    targets = [object_id for object_id, class_id, _, _ in instances if labels.get(class_id, '').endswith(('/PluginClassloader', '/PluginClassLoader'))]
    print('Parsed', len(instances), 'instances;', len(roots), 'roots;', len(targets), 'plugin loaders')
    for target in targets:
        queue = collections.deque([target])
        parents = {target: None}
        found = None
        while queue:
            current = queue.popleft()
            if current in roots:
                found = current
                break
            for parent, field in incoming[current]:
                if parent not in parents:
                    parents[parent] = (current, field)
                    queue.append(parent)
        print('\nTARGET', label(target))
        if found is None:
            print('No strong root path found (Reference.referent excluded)')
        else:
            print('ROOT', roots[found], label(found))
            while parents[found] is not None:
                child, field = parents[found]
                print(' ', field, '->', label(child))
                found = child

if __name__ == '__main__':
    analyze(sys.argv[1])
