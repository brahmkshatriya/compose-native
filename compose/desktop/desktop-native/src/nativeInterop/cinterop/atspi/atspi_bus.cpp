#include "atspi_internal.h"

namespace kld_atspi {

void append_cache_item(DBusMessageIter *array, const Object &object) {
    DBusMessageIter item;
    dbus_message_iter_open_container(array, DBUS_TYPE_STRUCT, nullptr, &item);
    append_object_reference(&item, object);
    append_object_reference(&item, {ObjectKind::Application, nullptr, nullptr});
    if (object.kind == ObjectKind::Application) {
        append_reference(&item, registry_service, root_path);
    } else {
        append_object_reference(&item, object_parent(object));
    }
    int32_t index = object_index_in_parent(object);
    int32_t child_count = static_cast<int32_t>(object_children(object).size());
    dbus_message_iter_append_basic(&item, DBUS_TYPE_INT32, &index);
    dbus_message_iter_append_basic(&item, DBUS_TYPE_INT32, &child_count);
    append_string_array(&item, object_interfaces(object));
    const std::string name_value = object_name(object);
    const char *name = name_value.c_str();
    dbus_message_iter_append_basic(&item, DBUS_TYPE_STRING, &name);
    uint32_t role = object_role(object);
    dbus_message_iter_append_basic(&item, DBUS_TYPE_UINT32, &role);
    const std::string description_value = object_description(object);
    const char *description = description_value.c_str();
    dbus_message_iter_append_basic(&item, DBUS_TYPE_STRING, &description);
    append_state_array(&item, object_states(object));
    dbus_message_iter_close_container(array, &item);
}

DBusMessage *handle_cache(DBusMessage *message) {
    const char *member = dbus_message_get_member(message);
    if (!member || std::strcmp(member, "GetItems") != 0) return nullptr;
    DBusMessage *reply = new_reply(message);
    DBusMessageIter iter;
    DBusMessageIter array;
    dbus_message_iter_init_append(reply, &iter);
    dbus_message_iter_open_container(&iter, DBUS_TYPE_ARRAY, "((so)(so)(so)iiassusau)", &array);
    append_cache_item(&array, {ObjectKind::Application, nullptr, nullptr});
    for (auto &window : windows) {
        append_cache_item(&array, {ObjectKind::Window, window.get(), nullptr});
        for (auto &[id, node] : window->nodes) append_cache_item(&array, {ObjectKind::Node, window.get(), &node});
    }
    dbus_message_iter_close_container(&iter, &array);
    return reply;
}

const char *introspection_xml = R"XML(
<node>
 <interface name="org.freedesktop.DBus.Introspectable">
  <method name="Introspect"><arg direction="out" type="s" name="xml_data"/></method>
 </interface>
 <interface name="org.freedesktop.DBus.Properties">
  <method name="Get"><arg direction="in" type="s" name="interface_name"/><arg direction="in" type="s" name="property_name"/><arg direction="out" type="v" name="value"/></method>
  <method name="GetAll"><arg direction="in" type="s" name="interface_name"/><arg direction="out" type="a{sv}" name="properties"/></method>
  <method name="Set"><arg direction="in" type="s" name="interface_name"/><arg direction="in" type="s" name="property_name"/><arg direction="in" type="v" name="value"/></method>
 </interface>
 <interface name="org.freedesktop.DBus.Peer">
  <method name="Ping"/>
 </interface>
 <interface name="org.a11y.atspi.Accessible">
  <method name="GetChildAtIndex"><arg direction="in" type="i" name="index"/><arg direction="out" type="(so)" name="child"/></method>
  <method name="GetChildren"><arg direction="out" type="a(so)" name="children"/></method>
  <method name="GetIndexInParent"><arg direction="out" type="i" name="index"/></method>
  <method name="GetRelationSet"><arg direction="out" type="a(ua(so))" name="relations"/></method>
  <method name="GetRole"><arg direction="out" type="u" name="role"/></method>
  <method name="GetRoleName"><arg direction="out" type="s" name="role_name"/></method>
  <method name="GetLocalizedRoleName"><arg direction="out" type="s" name="role_name"/></method>
  <method name="GetState"><arg direction="out" type="au" name="states"/></method>
  <method name="GetAttributes"><arg direction="out" type="a{ss}" name="attributes"/></method>
  <method name="GetApplication"><arg direction="out" type="(so)" name="application"/></method>
  <method name="GetInterfaces"><arg direction="out" type="as" name="interfaces"/></method>
  <property name="version" type="u" access="read"/>
  <property name="Name" type="s" access="read"/>
  <property name="Description" type="s" access="read"/>
  <property name="Parent" type="(so)" access="read"/>
  <property name="ChildCount" type="i" access="read"/>
  <property name="Locale" type="s" access="read"/>
  <property name="AccessibleId" type="s" access="read"/>
  <property name="HelpText" type="s" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.Application">
  <method name="GetLocale"><arg direction="in" type="u" name="locale_type"/><arg direction="out" type="s" name="locale"/></method>
  <method name="GetApplicationBusAddress"><arg direction="out" type="s" name="address"/></method>
  <property name="version" type="u" access="read"/>
  <property name="ToolkitName" type="s" access="read"/>
  <property name="ToolkitVersion" type="s" access="read"/>
  <property name="AtspiVersion" type="s" access="read"/>
  <property name="Version" type="s" access="read"/>
  <property name="InterfaceVersion" type="u" access="read"/>
  <property name="Id" type="i" access="readwrite"/>
 </interface>
 <interface name="org.a11y.atspi.Component">
  <method name="Contains"><arg direction="in" type="i" name="x"/><arg direction="in" type="i" name="y"/><arg direction="in" type="u" name="coord_type"/><arg direction="out" type="b" name="contains"/></method>
  <method name="GetAccessibleAtPoint"><arg direction="in" type="i" name="x"/><arg direction="in" type="i" name="y"/><arg direction="in" type="u" name="coord_type"/><arg direction="out" type="(so)" name="accessible"/></method>
  <method name="GetExtents"><arg direction="in" type="u" name="coord_type"/><arg direction="out" type="(iiii)" name="extents"/></method>
  <method name="GetPosition"><arg direction="in" type="u" name="coord_type"/><arg direction="out" type="i" name="x"/><arg direction="out" type="i" name="y"/></method>
  <method name="GetSize"><arg direction="out" type="i" name="width"/><arg direction="out" type="i" name="height"/></method>
  <method name="GetLayer"><arg direction="out" type="u" name="layer"/></method>
  <method name="GetMDIZOrder"><arg direction="out" type="n" name="order"/></method>
  <method name="GrabFocus"><arg direction="out" type="b" name="accepted"/></method>
  <method name="GetAlpha"><arg direction="out" type="d" name="alpha"/></method>
  <method name="SetExtents"><arg direction="in" type="i" name="x"/><arg direction="in" type="i" name="y"/><arg direction="in" type="i" name="width"/><arg direction="in" type="i" name="height"/><arg direction="in" type="u" name="coord_type"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="SetPosition"><arg direction="in" type="i" name="x"/><arg direction="in" type="i" name="y"/><arg direction="in" type="u" name="coord_type"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="SetSize"><arg direction="in" type="i" name="width"/><arg direction="in" type="i" name="height"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="ScrollTo"><arg direction="in" type="u" name="type"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="ScrollToPoint"><arg direction="in" type="u" name="coord_type"/><arg direction="in" type="i" name="x"/><arg direction="in" type="i" name="y"/><arg direction="out" type="b" name="accepted"/></method>
  <property name="version" type="u" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.Action">
  <method name="GetDescription"><arg direction="in" type="i" name="index"/><arg direction="out" type="s" name="description"/></method>
  <method name="GetName"><arg direction="in" type="i" name="index"/><arg direction="out" type="s" name="name"/></method>
  <method name="GetLocalizedName"><arg direction="in" type="i" name="index"/><arg direction="out" type="s" name="name"/></method>
  <method name="GetKeyBinding"><arg direction="in" type="i" name="index"/><arg direction="out" type="s" name="key_binding"/></method>
  <method name="DoAction"><arg direction="in" type="i" name="index"/><arg direction="out" type="b" name="accepted"/></method>
  <property name="version" type="u" access="read"/>
  <property name="NActions" type="i" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.Text">
  <method name="GetText"><arg direction="in" type="i" name="start_offset"/><arg direction="in" type="i" name="end_offset"/><arg direction="out" type="s" name="text"/></method>
  <method name="GetCharacterAtOffset"><arg direction="in" type="i" name="offset"/><arg direction="out" type="i" name="character"/></method>
  <method name="GetStringAtOffset"><arg direction="in" type="i" name="offset"/><arg direction="in" type="u" name="granularity"/><arg direction="out" type="s" name="text"/><arg direction="out" type="i" name="start_offset"/><arg direction="out" type="i" name="end_offset"/></method>
  <method name="GetTextAtOffset"><arg direction="in" type="i" name="offset"/><arg direction="in" type="u" name="boundary_type"/><arg direction="out" type="s" name="text"/><arg direction="out" type="i" name="start_offset"/><arg direction="out" type="i" name="end_offset"/></method>
  <method name="GetTextBeforeOffset"><arg direction="in" type="i" name="offset"/><arg direction="in" type="u" name="boundary_type"/><arg direction="out" type="s" name="text"/><arg direction="out" type="i" name="start_offset"/><arg direction="out" type="i" name="end_offset"/></method>
  <method name="GetTextAfterOffset"><arg direction="in" type="i" name="offset"/><arg direction="in" type="u" name="boundary_type"/><arg direction="out" type="s" name="text"/><arg direction="out" type="i" name="start_offset"/><arg direction="out" type="i" name="end_offset"/></method>
  <method name="GetNSelections"><arg direction="out" type="i" name="count"/></method>
  <method name="GetSelection"><arg direction="in" type="i" name="selection_index"/><arg direction="out" type="i" name="start_offset"/><arg direction="out" type="i" name="end_offset"/></method>
  <method name="SetCaretOffset"><arg direction="in" type="i" name="offset"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="AddSelection"><arg direction="in" type="i" name="start_offset"/><arg direction="in" type="i" name="end_offset"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="RemoveSelection"><arg direction="in" type="i" name="selection_index"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="SetSelection"><arg direction="in" type="i" name="selection_index"/><arg direction="in" type="i" name="start_offset"/><arg direction="in" type="i" name="end_offset"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="ScrollSubstringTo"><arg direction="in" type="i" name="start_offset"/><arg direction="in" type="i" name="end_offset"/><arg direction="in" type="u" name="type"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="ScrollSubstringToPoint"><arg direction="in" type="i" name="start_offset"/><arg direction="in" type="i" name="end_offset"/><arg direction="in" type="u" name="coord_type"/><arg direction="in" type="i" name="x"/><arg direction="in" type="i" name="y"/><arg direction="out" type="b" name="accepted"/></method>
  <property name="version" type="u" access="read"/>
  <property name="CharacterCount" type="i" access="read"/>
  <property name="CaretOffset" type="i" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.EditableText">
  <method name="SetTextContents"><arg direction="in" type="s" name="newContents"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="InsertText"><arg direction="in" type="i" name="position"/><arg direction="in" type="s" name="text"/><arg direction="in" type="i" name="length"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="CopyText"><arg direction="in" type="i" name="startPos"/><arg direction="in" type="i" name="endPos"/></method>
  <method name="CutText"><arg direction="in" type="i" name="startPos"/><arg direction="in" type="i" name="endPos"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="DeleteText"><arg direction="in" type="i" name="startPos"/><arg direction="in" type="i" name="endPos"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="PasteText"><arg direction="in" type="i" name="position"/><arg direction="out" type="b" name="accepted"/></method>
  <property name="version" type="u" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.Image">
  <method name="GetImageExtents"><arg direction="in" type="u" name="coordType"/><arg direction="out" type="(iiii)" name="extents"/></method>
  <method name="GetImagePosition"><arg direction="in" type="u" name="coordType"/><arg direction="out" type="i" name="x"/><arg direction="out" type="i" name="y"/></method>
  <method name="GetImageSize"><arg direction="out" type="i" name="width"/><arg direction="out" type="i" name="height"/></method>
  <property name="version" type="u" access="read"/>
  <property name="ImageDescription" type="s" access="read"/>
  <property name="ImageLocale" type="s" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.Selection">
  <method name="GetSelectedChild"><arg direction="in" type="i" name="selectedChildIndex"/><arg direction="out" type="(so)" name="child"/></method>
  <method name="SelectChild"><arg direction="in" type="i" name="childIndex"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="DeselectSelectedChild"><arg direction="in" type="i" name="selectedChildIndex"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="IsChildSelected"><arg direction="in" type="i" name="childIndex"/><arg direction="out" type="b" name="selected"/></method>
  <method name="SelectAll"><arg direction="out" type="b" name="accepted"/></method>
  <method name="ClearSelection"><arg direction="out" type="b" name="accepted"/></method>
  <method name="DeselectChild"><arg direction="in" type="i" name="childIndex"/><arg direction="out" type="b" name="accepted"/></method>
  <property name="version" type="u" access="read"/>
  <property name="NSelectedChildren" type="i" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.Table">
  <method name="GetAccessibleAt"><arg direction="in" type="i" name="row"/><arg direction="in" type="i" name="column"/><arg direction="out" type="(so)" name="cell"/></method>
  <method name="GetIndexAt"><arg direction="in" type="i" name="row"/><arg direction="in" type="i" name="column"/><arg direction="out" type="i" name="index"/></method>
  <method name="GetRowAtIndex"><arg direction="in" type="i" name="index"/><arg direction="out" type="i" name="row"/></method>
  <method name="GetColumnAtIndex"><arg direction="in" type="i" name="index"/><arg direction="out" type="i" name="column"/></method>
  <method name="GetRowDescription"><arg direction="in" type="i" name="row"/><arg direction="out" type="s" name="description"/></method>
  <method name="GetColumnDescription"><arg direction="in" type="i" name="column"/><arg direction="out" type="s" name="description"/></method>
  <method name="GetRowExtentAt"><arg direction="in" type="i" name="row"/><arg direction="in" type="i" name="column"/><arg direction="out" type="i" name="extent"/></method>
  <method name="GetColumnExtentAt"><arg direction="in" type="i" name="row"/><arg direction="in" type="i" name="column"/><arg direction="out" type="i" name="extent"/></method>
  <method name="GetRowHeader"><arg direction="in" type="i" name="row"/><arg direction="out" type="(so)" name="header"/></method>
  <method name="GetColumnHeader"><arg direction="in" type="i" name="column"/><arg direction="out" type="(so)" name="header"/></method>
  <method name="GetSelectedRows"><arg direction="out" type="ai" name="rows"/></method>
  <method name="GetSelectedColumns"><arg direction="out" type="ai" name="columns"/></method>
  <method name="IsRowSelected"><arg direction="in" type="i" name="row"/><arg direction="out" type="b" name="selected"/></method>
  <method name="IsColumnSelected"><arg direction="in" type="i" name="column"/><arg direction="out" type="b" name="selected"/></method>
  <method name="IsSelected"><arg direction="in" type="i" name="row"/><arg direction="in" type="i" name="column"/><arg direction="out" type="b" name="selected"/></method>
  <method name="AddRowSelection"><arg direction="in" type="i" name="row"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="AddColumnSelection"><arg direction="in" type="i" name="column"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="RemoveRowSelection"><arg direction="in" type="i" name="row"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="RemoveColumnSelection"><arg direction="in" type="i" name="column"/><arg direction="out" type="b" name="accepted"/></method>
  <method name="GetRowColumnExtentsAtIndex"><arg direction="in" type="i" name="index"/><arg direction="out" type="b" name="valid"/><arg direction="out" type="i" name="row"/><arg direction="out" type="i" name="column"/><arg direction="out" type="i" name="rowExtent"/><arg direction="out" type="i" name="columnExtent"/><arg direction="out" type="b" name="selected"/></method>
  <property name="version" type="u" access="read"/>
  <property name="NRows" type="i" access="read"/>
  <property name="NColumns" type="i" access="read"/>
  <property name="Caption" type="(so)" access="read"/>
  <property name="Summary" type="(so)" access="read"/>
  <property name="NSelectedRows" type="i" access="read"/>
  <property name="NSelectedColumns" type="i" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.TableCell">
  <method name="GetRowColumnSpan"><arg direction="out" type="b" name="valid"/><arg direction="out" type="i" name="row"/><arg direction="out" type="i" name="column"/><arg direction="out" type="i" name="rowSpan"/><arg direction="out" type="i" name="columnSpan"/></method>
  <method name="GetColumnHeaderCells"><arg direction="out" type="a(so)" name="headers"/></method>
  <method name="GetRowHeaderCells"><arg direction="out" type="a(so)" name="headers"/></method>
  <property name="version" type="u" access="read"/>
  <property name="ColumnSpan" type="i" access="read"/>
  <property name="Position" type="(ii)" access="read"/>
  <property name="RowSpan" type="i" access="read"/>
  <property name="Table" type="(so)" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.Value">
  <method name="SetCurrentValue"><arg direction="in" type="d" name="value"/><arg direction="out" type="b" name="accepted"/></method>
  <property name="version" type="u" access="read"/>
  <property name="MinimumValue" type="d" access="read"/>
  <property name="MaximumValue" type="d" access="read"/>
  <property name="MinimumIncrement" type="d" access="read"/>
  <property name="CurrentValue" type="d" access="readwrite"/>
  <property name="Text" type="s" access="read"/>
 </interface>
 <interface name="org.a11y.atspi.Cache">
  <method name="GetItems"><arg direction="out" type="a((so)(so)(so)iiassusau)" name="items"/></method>
  <signal name="AddAccessible"><arg type="((so)(so)(so)iiassusau)" name="item"/></signal>
  <signal name="RemoveAccessible"><arg type="(so)" name="accessible"/></signal>
  <property name="version" type="u" access="read"/>
 </interface>
</node>)XML";

DBusHandlerResult message_handler(DBusConnection *, DBusMessage *message, void *) {
    const char *path = dbus_message_get_path(message);
    const char *interface_name = dbus_message_get_interface(message);
    const char *member = dbus_message_get_member(message);
    if (!path || !member) return DBUS_HANDLER_RESULT_NOT_YET_HANDLED;

    if (interface_name && std::strcmp(interface_name, peer_interface) == 0 && std::strcmp(member, "Ping") == 0) {
        send_reply(new_reply(message));
        return DBUS_HANDLER_RESULT_HANDLED;
    }
    if (interface_name && std::strcmp(interface_name, introspectable_interface) == 0 && std::strcmp(member, "Introspect") == 0) {
        send_reply(string_reply(message, introspection_xml));
        return DBUS_HANDLER_RESULT_HANDLED;
    }
    if (std::strcmp(path, cache_path) == 0) {
        Object cache_object{};
        DBusMessage *reply = nullptr;
        if (interface_name && std::strcmp(interface_name, properties_interface) == 0) reply = handle_properties(message, cache_object);
        else if (interface_name && std::strcmp(interface_name, cache_interface) == 0) reply = handle_cache(message);
        if (reply) { send_reply(reply); return DBUS_HANDLER_RESULT_HANDLED; }
    }

    Object object = find_object(path);
    if (object.kind == ObjectKind::Missing) {
        send_reply(new_error(message, DBUS_ERROR_UNKNOWN_OBJECT, "Unknown Compose accessibility object"));
        return DBUS_HANDLER_RESULT_HANDLED;
    }

    DBusMessage *reply = nullptr;
    if (interface_name && std::strcmp(interface_name, properties_interface) == 0) reply = handle_properties(message, object);
    else if (interface_name && std::strcmp(interface_name, accessible_interface) == 0) reply = handle_accessible(message, object);
    else if (interface_name && std::strcmp(interface_name, application_interface) == 0) reply = handle_application(message, object);
    else if (interface_name && std::strcmp(interface_name, component_interface) == 0) reply = handle_component(message, object);
    else if (interface_name && std::strcmp(interface_name, action_interface) == 0) reply = handle_action(message, object);
    else if (interface_name && std::strcmp(interface_name, text_interface) == 0) reply = handle_text(message, object);
    else if (interface_name && std::strcmp(interface_name, editable_text_interface) == 0) reply = handle_editable_text(message, object);
    else if (interface_name && std::strcmp(interface_name, image_interface) == 0) reply = handle_image(message, object);
    else if (interface_name && std::strcmp(interface_name, selection_interface) == 0) reply = handle_selection(message, object);
    else if (interface_name && std::strcmp(interface_name, table_interface) == 0) reply = handle_table(message, object);
    else if (interface_name && std::strcmp(interface_name, table_cell_interface) == 0) reply = handle_table_cell(message, object);
    else if (interface_name && std::strcmp(interface_name, value_interface) == 0) reply = handle_value(message, object);

    if (!reply) reply = new_error(message, DBUS_ERROR_UNKNOWN_METHOD, "Unsupported AT-SPI method");
    send_reply(reply);
    return DBUS_HANDLER_RESULT_HANDLED;
}

DBusObjectPathVTable object_vtable = {nullptr, message_handler, nullptr, nullptr, nullptr, nullptr};

std::string get_accessibility_bus_address() {
    DBusError error;
    dbus_error_init(&error);
    DBusConnection *session = dbus_bus_get_private(DBUS_BUS_SESSION, &error);
    if (!session) { dbus_error_free(&error); return {}; }
    dbus_connection_set_exit_on_disconnect(session, FALSE);
    DBusMessage *request = dbus_message_new_method_call(a11y_bus_service, a11y_bus_path, a11y_bus_interface, "GetAddress");
    DBusMessage *reply = request ? dbus_connection_send_with_reply_and_block(session, request, 3000, &error) : nullptr;
    if (request) dbus_message_unref(request);
    std::string address;
    const char *raw_address = nullptr;
    if (reply && dbus_message_get_args(reply, &error, DBUS_TYPE_STRING, &raw_address, DBUS_TYPE_INVALID) && raw_address) {
        address = raw_address;
    }
    if (reply) dbus_message_unref(reply);
    dbus_connection_close(session);
    dbus_connection_unref(session);
    dbus_error_free(&error);
    return address;
}

bool register_application() {
    DBusMessage *request = dbus_message_new_method_call(
        registry_service,
        registry_path,
        socket_interface,
        "Embed"
    );
    if (!request) return false;
    DBusMessageIter iter;
    dbus_message_iter_init_append(request, &iter);
    append_reference(&iter, unique_name, root_path);
    dbus_message_set_no_reply(request, TRUE);
    dbus_uint32_t serial = 0;
    const bool sent = dbus_connection_send(accessibility_bus, request, &serial) != FALSE;
    dbus_message_unref(request);
    if (sent) dbus_connection_flush(accessibility_bus);
    return sent;
}

bool env_flag_enabled(const char *name) {
    const char *value = std::getenv(name);
    return value != nullptr && value[0] != '\0' && std::strcmp(value, "0") != 0;
}

void apply_status_properties(DBusMessageIter *dict_iter) {
    if (!dict_iter || dbus_message_iter_get_arg_type(dict_iter) != DBUS_TYPE_ARRAY) return;
    DBusMessageIter entries;
    dbus_message_iter_recurse(dict_iter, &entries);
    while (dbus_message_iter_get_arg_type(&entries) == DBUS_TYPE_DICT_ENTRY) {
        DBusMessageIter entry;
        dbus_message_iter_recurse(&entries, &entry);
        const char *key = nullptr;
        if (dbus_message_iter_get_arg_type(&entry) == DBUS_TYPE_STRING) {
            dbus_message_iter_get_basic(&entry, &key);
            if (dbus_message_iter_next(&entry) &&
                dbus_message_iter_get_arg_type(&entry) == DBUS_TYPE_VARIANT) {
                DBusMessageIter variant;
                dbus_message_iter_recurse(&entry, &variant);
                if (dbus_message_iter_get_arg_type(&variant) == DBUS_TYPE_BOOLEAN && key != nullptr) {
                    dbus_bool_t flag = FALSE;
                    dbus_message_iter_get_basic(&variant, &flag);
                    if (std::strcmp(key, "IsEnabled") == 0) {
                        accessibility_is_enabled = flag != FALSE;
                    } else if (std::strcmp(key, "ScreenReaderEnabled") == 0) {
                        screen_reader_enabled = flag != FALSE;
                    }
                }
            }
        }
        dbus_message_iter_next(&entries);
    }
    accessibility_status_enabled = accessibility_is_enabled || screen_reader_enabled;
}

void query_initial_accessibility_status(DBusConnection *session) {
    DBusMessage *request = dbus_message_new_method_call(
        a11y_bus_service,
        a11y_bus_path,
        properties_interface,
        "GetAll"
    );
    if (!request) return;
    const char *iface = a11y_status_interface;
    dbus_message_append_args(request, DBUS_TYPE_STRING, &iface, DBUS_TYPE_INVALID);
    DBusError error;
    dbus_error_init(&error);
    DBusMessage *reply = dbus_connection_send_with_reply_and_block(session, request, 500, &error);
    dbus_message_unref(request);
    if (reply) {
        DBusMessageIter iter;
        if (dbus_message_iter_init(reply, &iter)) apply_status_properties(&iter);
        dbus_message_unref(reply);
    }
    dbus_error_free(&error);
}

void init_accessibility_status() {
    if (env_flag_enabled("NO_AT_BRIDGE")) {
        status_bus_initialized = true;
        accessibility_status_enabled = false;
        return;
    }
    if (env_flag_enabled("KTNATIVE_ATSPI_ALWAYS_ENABLE") ||
        env_flag_enabled("ACCESSIBILITY_ENABLED") ||
        env_flag_enabled("QT_LINUX_ACCESSIBILITY_ALWAYS_ON")) {
        status_bus_initialized = true;
        accessibility_status_enabled = true;
        return;
    }
    DBusError error;
    dbus_error_init(&error);
    status_bus = dbus_bus_get_private(DBUS_BUS_SESSION, &error);
    if (!status_bus) {
        dbus_error_free(&error);
        return;
    }
    dbus_connection_set_exit_on_disconnect(status_bus, FALSE);
    dbus_bus_add_match(
        status_bus,
        "type='signal',interface='org.freedesktop.DBus.Properties',member='PropertiesChanged',"
        "path='/org/a11y/bus',arg0='org.a11y.Status'",
        &error
    );
    dbus_error_free(&error);
    query_initial_accessibility_status(status_bus);
    status_bus_initialized = true;
}

void poll_accessibility_status() {
    if (!status_bus) return;
    const auto now = std::chrono::steady_clock::now();
    if (now < next_status_poll) return;
    next_status_poll = now + std::chrono::milliseconds(250);
    dbus_connection_read_write(status_bus, 0);
    while (DBusMessage *message = dbus_connection_pop_message(status_bus)) {
        if (dbus_message_is_signal(message, properties_interface, "PropertiesChanged")) {
            DBusMessageIter iter;
            if (dbus_message_iter_init(message, &iter) &&
                dbus_message_iter_get_arg_type(&iter) == DBUS_TYPE_STRING) {
                const char *iface = nullptr;
                dbus_message_iter_get_basic(&iter, &iface);
                if (iface && std::strcmp(iface, a11y_status_interface) == 0 &&
                    dbus_message_iter_next(&iter)) {
                    apply_status_properties(&iter);
                }
            }
        }
        dbus_message_unref(message);
    }
}

bool ensure_accessibility_bus() {
    if (accessibility_bus) return true;
    if (env_flag_enabled("NO_AT_BRIDGE")) return false;
    if (!status_bus_initialized) {
        const auto now = std::chrono::steady_clock::now();
        if (now < next_connection_attempt) return false;
        next_connection_attempt = now + std::chrono::seconds(5);
        init_accessibility_status();
        if (!accessibility_status_enabled) return false;
    } else {
        poll_accessibility_status();
        if (!accessibility_status_enabled) return false;
        const auto now = std::chrono::steady_clock::now();
        if (now < next_connection_attempt) return false;
        next_connection_attempt = now + std::chrono::seconds(5);
    }

    const std::string address = get_accessibility_bus_address();
    if (address.empty()) return false;
    DBusError error;
    dbus_error_init(&error);
    accessibility_bus = dbus_connection_open_private(address.c_str(), &error);
    if (!accessibility_bus || !dbus_bus_register(accessibility_bus, &error)) {
        if (accessibility_bus) {
            dbus_connection_close(accessibility_bus);
            dbus_connection_unref(accessibility_bus);
        }
        accessibility_bus = nullptr;
        dbus_error_free(&error);
        return false;
    }
    dbus_connection_set_exit_on_disconnect(accessibility_bus, FALSE);
    unique_name = safe(dbus_bus_get_unique_name(accessibility_bus));
    accessibility_bus_address = address;
    const bool paths_registered =
        dbus_connection_register_fallback(accessibility_bus, accessible_prefix, &object_vtable, nullptr) &&
        dbus_connection_register_object_path(accessibility_bus, cache_path, &object_vtable, nullptr);
    if (!paths_registered || unique_name.empty() || !register_application()) {
        dbus_connection_close(accessibility_bus);
        dbus_connection_unref(accessibility_bus);
        accessibility_bus = nullptr;
        unique_name.clear();
        accessibility_bus_address.clear();
        dbus_error_free(&error);
        return false;
    }
    dbus_error_free(&error);
    return true;
}

void emit_cache_signal(const char *member, const Object &object) {
    if (!accessibility_bus) return;
    DBusMessage *signal = dbus_message_new_signal(cache_path, cache_interface, member);
    if (!signal) return;
    DBusMessageIter iter;
    dbus_message_iter_init_append(signal, &iter);
    if (std::strcmp(member, "AddAccessible") == 0) {
        append_cache_item(&iter, object);
    } else {
        append_object_reference(&iter, object);
    }
    dbus_uint32_t serial = 0;
    dbus_connection_send(accessibility_bus, signal, &serial);
    dbus_message_unref(signal);
}

void append_empty_event_properties(DBusMessageIter *iter) {
    DBusMessageIter attributes;
    dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "{sv}", &attributes);
    dbus_message_iter_close_container(iter, &attributes);
}

void emit_object_event(
    const std::string &path,
    const char *member,
    const char *detail,
    int32_t detail1,
    int32_t detail2,
    const char *variant_signature,
    const std::function<void(DBusMessageIter *)> &append_variant
) {
    if (!accessibility_bus) return;
    DBusMessage *signal = dbus_message_new_signal(path.c_str(), object_event_interface, member);
    if (!signal) return;
    DBusMessageIter iter;
    DBusMessageIter variant;
    dbus_message_iter_init_append(signal, &iter);
    dbus_message_iter_append_basic(&iter, DBUS_TYPE_STRING, &detail);
    dbus_message_iter_append_basic(&iter, DBUS_TYPE_INT32, &detail1);
    dbus_message_iter_append_basic(&iter, DBUS_TYPE_INT32, &detail2);
    dbus_message_iter_open_container(&iter, DBUS_TYPE_VARIANT, variant_signature, &variant);
    append_variant(&variant);
    dbus_message_iter_close_container(&iter, &variant);
    append_empty_event_properties(&iter);
    dbus_uint32_t serial = 0;
    dbus_connection_send(accessibility_bus, signal, &serial);
    dbus_message_unref(signal);
}

void emit_children_changed_path(
    const std::string &parent_path,
    const std::string &child_path,
    int32_t index,
    bool added
) {
    emit_object_event(
        parent_path,
        "ChildrenChanged",
        added ? "add" : "remove",
        index,
        0,
        "(so)",
        [&](DBusMessageIter *variant) { append_reference(variant, unique_name, child_path); }
    );
}

void emit_children_changed(const Object &parent, const Object &child, bool added) {
    if (parent.kind == ObjectKind::Missing || child.kind == ObjectKind::Missing) return;
    emit_children_changed_path(
        object_path(parent),
        object_path(child),
        object_index_in_parent(child),
        added
    );
}

void emit_property_string(const std::string &path, const char *property, const std::string &value) {
    emit_object_event(path, "PropertyChange", property, 0, 0, "s", [&](DBusMessageIter *variant) {
        const char *text = value.c_str();
        dbus_message_iter_append_basic(variant, DBUS_TYPE_STRING, &text);
    });
}

void emit_property_uint32(const std::string &path, const char *property, uint32_t value) {
    emit_object_event(path, "PropertyChange", property, 0, 0, "u", [&](DBusMessageIter *variant) {
        dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
    });
}

void emit_property_double(const std::string &path, const char *property, double value) {
    emit_object_event(path, "PropertyChange", property, 0, 0, "d", [&](DBusMessageIter *variant) {
        dbus_message_iter_append_basic(variant, DBUS_TYPE_DOUBLE, &value);
    });
}

const char *state_name(uint32_t state) {
    static const char *names[] = {
        "invalid", "active", "armed", "busy", "checked", "collapsed", "defunct",
        "editable", "enabled", "expandable", "expanded", "focusable", "focused",
        "has-tooltip", "horizontal", "iconified", "modal", "multi-line",
        "multiselectable", "opaque", "pressed", "resizable", "selectable", "selected",
        "sensitive", "showing", "single-line", "stale", "transient", "vertical", "visible",
        "manages-descendants", "indeterminate", "required", "truncated", "animated",
        "invalid-entry", "supports-autocompletion", "selectable-text", "is-default", "visited",
        "checkable", "has-popup", "read-only"
    };
    return state < sizeof(names) / sizeof(names[0]) ? names[state] : "unknown";
}

void emit_state_changes(const std::string &path, uint64_t before, uint64_t after) {
    const uint64_t changed = before ^ after;
    for (uint32_t state = 0; state < 64; ++state) {
        if (!(changed & state_bit(state))) continue;
        const int32_t enabled = (after & state_bit(state)) ? 1 : 0;
        emit_object_event(path, "StateChanged", state_name(state), enabled, 0, "i", [&](DBusMessageIter *variant) {
            int32_t value = 0;
            dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
        });
    }
}

void emit_bounds_changed(const std::string &path, const Node &node) {
    emit_object_event(path, "BoundsChanged", "", 0, 0, "(iiii)", [&](DBusMessageIter *variant) {
        DBusMessageIter bounds;
        dbus_message_iter_open_container(variant, DBUS_TYPE_STRUCT, nullptr, &bounds);
        dbus_message_iter_append_basic(&bounds, DBUS_TYPE_INT32, &node.x);
        dbus_message_iter_append_basic(&bounds, DBUS_TYPE_INT32, &node.y);
        dbus_message_iter_append_basic(&bounds, DBUS_TYPE_INT32, &node.width);
        dbus_message_iter_append_basic(&bounds, DBUS_TYPE_INT32, &node.height);
        dbus_message_iter_close_container(variant, &bounds);
    });
}

int32_t utf8_character_count(const std::string &text) {
    int32_t count = 0;
    for (unsigned char byte : text) if ((byte & 0xc0u) != 0x80u) ++count;
    return count;
}

void emit_text_replaced(const std::string &path, const std::string &before, const std::string &after) {
    if (!before.empty()) {
        emit_object_event(path, "TextChanged", "delete", 0, utf8_character_count(before), "s", [&](DBusMessageIter *variant) {
            const char *text = before.c_str();
            dbus_message_iter_append_basic(variant, DBUS_TYPE_STRING, &text);
        });
    }
    if (!after.empty()) {
        emit_object_event(path, "TextChanged", "insert", 0, utf8_character_count(after), "s", [&](DBusMessageIter *variant) {
            const char *text = after.c_str();
            dbus_message_iter_append_basic(variant, DBUS_TYPE_STRING, &text);
        });
    }
}

void emit_caret_moved(const std::string &path, int32_t position) {
    emit_object_event(path, "TextCaretMoved", "", position, 0, "i", [&](DBusMessageIter *variant) {
        int32_t value = 0;
        dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
    });
}



}  // namespace kld_atspi
