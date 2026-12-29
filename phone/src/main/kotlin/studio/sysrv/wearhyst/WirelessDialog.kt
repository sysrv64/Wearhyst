// SPDX-License-Identifier: Apache-2.0
package studio.sysrv.wearhyst

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable fun WirelessDialog(h:Home) {
    val ctx=LocalContext.current
    var pairingPort by remember{mutableStateOf("")}
    val code=remember(h.paired){TextFieldState()}
    val connecting=h.paired
    val port=if(connecting)h.connectPort else pairingPort
    val go={
        // Permission callbacks can run after the field changed; revalidate.
        val validPort=port.toIntOrNull()
        if(validPort!=null && validPort in 1..65535 && WirelessEndpoint.localIpv4(h.host)){
            if(connecting)h.wireless(validPort)
            else if(code.text.matches(Regex("[0-9]{6}"))){h.pair(validPort,code.text.toString());code.clearText()}
        }
    }
    var findRequested by remember{mutableStateOf(false)}
    val discover={
        h.discoverAdbPort(connecting){pairingPort=it}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        if(it){if(findRequested)discover() else go()}else h.notice(R.string.permission)
        findRequested=false
    }
    val authorize:(Boolean)->Unit={find->
        if(Build.VERSION.SDK_INT>=37 && ctx.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)!=PackageManager.PERMISSION_GRANTED){
            findRequested=find
            permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }else if(find)discover() else go()
    }
    Mini(s(R.string.wireless),{if(h.work==null)h.showAdb=false}) {
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(!connecting,{h.paired=false},{Text(s(R.string.pair))},enabled=h.work==null)
            FilterChip(connecting,{h.paired=true},{Text(s(R.string.connect))},enabled=h.work==null)
        }
        Text(s(if(connecting)R.string.connect_help else R.string.pair_help),
            Modifier.padding(vertical=10.dp),style=type.bodyMedium)
        OutlinedTextField(h.host,{h.host=it.filter{c->c in '0'..'9'||c=='.'}.take(15)},enabled=h.work==null,
            label={Text(s(R.string.ip))},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
        OutlinedTextField(port,{val digits=it.filter{c->c in '0'..'9'}.take(5);if(connecting)h.connectPort=digits else pairingPort=digits},enabled=h.work==null,
            label={Text(s(if(connecting)R.string.port else R.string.pair_port))},singleLine=true,
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
        OutlinedButton({authorize(true)},Modifier.fillMaxWidth().padding(top=6.dp),enabled=h.work==null &&
            (WirelessEndpoint.localIpv4(h.host)||(connecting && h.canDiscoverSavedPort))){
            Text(s(R.string.adb_find_port))
        }
        if(!connecting)OutlinedSecureTextField(code,enabled=h.work==null,label={Text(s(R.string.code))},
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword))
        Button({authorize(false)},Modifier.fillMaxWidth().padding(top=12.dp),enabled=h.work==null &&
            WirelessEndpoint.localIpv4(h.host) &&
            (port.toIntOrNull()?:0) in 1..65535 && (connecting || code.text.matches(Regex("[0-9]{6}")))){
            Text(s(if(connecting)R.string.connect else R.string.pair))
        }
    }
}
